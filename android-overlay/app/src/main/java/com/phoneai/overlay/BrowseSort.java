package com.phoneai.overlay;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 瀏覽資料夾的排序與顯示用文字（純 Java）。資料夾一律排在檔案前面；資料夾沒有大小，依大小排序時資料夾照名稱排。 */
final class BrowseSort {
    private BrowseSort() { }

    static final int NAME = 0, TIME_DESC = 1, TIME_ASC = 2, SIZE_DESC = 3, SIZE_ASC = 4, COUNT = 5;

    /** 列 {類型, 大小, 路徑, 時間} 的最後一段檔名。 */
    static String nameOf(String[] r) {
        String t = r[2].endsWith("/") ? r[2].substring(0, r[2].length() - 1) : r[2];   // 磁碟根目錄「C:/」要去掉最後的 /
        return t.contains("/") ? t.substring(t.lastIndexOf('/') + 1) : t;
    }

    static long sizeOf(String[] r) {
        try { return Long.parseLong(r[1]); } catch (NumberFormatException e) { return 0; }
    }

    static long timeOf(String[] r) {
        if (r.length < 4) return 0;
        try { return Long.parseLong(r[3]); } catch (NumberFormatException e) { return 0; }
    }

    static List<String[]> sorted(List<String[]> rows, int mode) {
        List<String[]> out = new ArrayList<>(rows);
        Collections.sort(out, (x, y) -> {
            boolean dx = "D".equals(x[0]), dy = "D".equals(y[0]);
            if (dx != dy) return dx ? -1 : 1;
            int c = 0;
            switch (mode) {
                case TIME_DESC: c = Long.compare(timeOf(y), timeOf(x)); break;
                case TIME_ASC: c = Long.compare(timeOf(x), timeOf(y)); break;
                case SIZE_DESC: c = dx ? 0 : Long.compare(sizeOf(y), sizeOf(x)); break;
                case SIZE_ASC: c = dx ? 0 : Long.compare(sizeOf(x), sizeOf(y)); break;
                default: break;
            }
            return c != 0 ? c : nameOf(x).compareToIgnoreCase(nameOf(y));
        });
        return out;
    }

    /** 修改時間顯示成「2026-11-27 14:03」；沒有時間回空字串。 */
    static String when(long millis) {
        if (millis <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(millis));
    }
}
