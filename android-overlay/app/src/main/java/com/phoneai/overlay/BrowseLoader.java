package com.phoneai.overlay;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 瀏覽資料夾時的分頁讀取（純 Java，可以用假的來源測試）。
 * 新版對方：每頁最後多一行「#\t總數」，一頁一頁讀，讀到一頁就先交給畫面顯示；
 * 舊版對方（含電腦版、沒有那一行）：一次就是完整份。
 */
final class BrowseLoader {
    private BrowseLoader() { }

    static final int FIRST_PAGE = 60, PAGE = 400;

    interface Source { String page(String path, int off, int n) throws IOException; }

    interface Sink {
        /** 讀到一頁：rows＝這一頁的項目；loaded＝目前讀到幾項；total＝總共幾項（完整份時＝loaded）。回 false＝不要再讀了（使用者已經離開）。 */
        boolean page(List<String[]> rows, int loaded, int total);
    }

    /** 全部讀完回完整清單（依對方給的順序）；中途被 Sink 叫停回 null。 */
    static List<String[]> loadAll(Source src, String path, Sink sink) throws IOException {
        String raw = src.page(path, 0, FIRST_PAGE);
        int total = total(raw);
        List<String[]> all = rows(raw);
        if (total < 0) {   // 舊版對方：已經是完整份
            return sink.page(all, all.size(), all.size()) ? all : null;
        }
        if (!sink.page(all, all.size(), total)) return null;
        int off = FIRST_PAGE;
        while (off < total) {
            String more = src.page(path, off, PAGE);
            List<String[]> r = rows(more);
            all.addAll(r);
            off += PAGE;
            if (!sink.page(r, all.size(), total)) return null;
        }
        return all;
    }

    /** 每行 類型\t大小\t時間\t路徑 → {類型, 大小, 路徑, 時間}；不是這個格式的行（例如總數那行）略過。 */
    static List<String[]> rows(String raw) {
        List<String[]> out = new ArrayList<>();
        if (raw == null) return out;
        for (String line : raw.split("\n")) {
            String[] f = line.split("\t", 4);
            if (f.length == 4 && !"#".equals(f[0])) out.add(new String[]{f[0], f[1], f[3], f[2]});
        }
        return out;
    }

    /** 回應最後那行「#\t總數」的總數；沒有就 -1（舊版對方）。 */
    static int total(String raw) {
        if (raw == null) return -1;
        int end = raw.length();
        while (end > 0 && (raw.charAt(end - 1) == '\n' || raw.charAt(end - 1) == '\r')) end--;
        int start = raw.lastIndexOf('\n', end - 1) + 1;
        String last = raw.substring(start, end);
        if (!last.startsWith("#\t")) return -1;
        try {
            return Math.max(0, Integer.parseInt(last.substring(2).trim()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
