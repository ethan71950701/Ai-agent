package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/** 瀏覽資料夾：分頁讀取、舊版對方、排序、伺服器端分頁。 */
public class BrowseLoaderTest {

    /** 假的新版對方：n 個項目「f000…」，依頁回傳，最後一行「#\t總數」。 */
    static BrowseLoader.Source newServer(int count, List<int[]> calls) {
        return (path, off, n) -> {
            calls.add(new int[]{off, n});
            StringBuilder sb = new StringBuilder();
            for (int i = off; i < Math.min(count, off + n); i++) sb.append("F\t").append(i).append('\t').append(1000 + i).append('\t').append(String.format("d/f%03d", i)).append('\n');
            return sb.append("#\t").append(count).append('\n').toString();
        };
    }

    @Test public void pagesUntilEverythingIsRead() throws Exception {
        List<int[]> calls = new ArrayList<>();
        List<Integer> loadedSeen = new ArrayList<>();
        List<String[]> all = BrowseLoader.loadAll(newServer(1000, calls), "d", (rows, loaded, total) -> { loadedSeen.add(loaded); assertEquals(1000, total); return true; });
        assertEquals(1000, all.size());
        assertEquals("d/f000", all.get(0)[2]);
        assertEquals("d/f999", all.get(999)[2]);
        assertEquals("第一頁小、之後每頁大", BrowseLoader.FIRST_PAGE, calls.get(0)[1]);
        assertEquals(BrowseLoader.FIRST_PAGE, calls.get(1)[0]);
        assertEquals(BrowseLoader.PAGE, calls.get(1)[1]);
        assertEquals("第一頁讀到就先交出去", Integer.valueOf(BrowseLoader.FIRST_PAGE), loadedSeen.get(0));
        assertEquals(Integer.valueOf(1000), loadedSeen.get(loadedSeen.size() - 1));
    }

    @Test public void smallFolderIsOnePage() throws Exception {
        List<int[]> calls = new ArrayList<>();
        List<String[]> all = BrowseLoader.loadAll(newServer(10, calls), "d", (rows, loaded, total) -> true);
        assertEquals(10, all.size());
        assertEquals(1, calls.size());
    }

    @Test public void oldServerAnswersEverythingAtOnce() throws Exception {
        BrowseLoader.Source old = (path, off, n) -> "D\t0\t5\tA\nF\t3\t6\tA/x.txt\n";   // 舊版：不認得 off／n，沒有「#」那行
        int[] pages = {0};
        List<String[]> all = BrowseLoader.loadAll(old, "A", (rows, loaded, total) -> { pages[0]++; assertEquals(loaded, total); return true; });
        assertEquals(2, all.size());
        assertEquals(1, pages[0]);
        assertEquals("6", all.get(1)[3]);   // 時間放在第四格
    }

    @Test public void sinkCanStopTheLoad() throws Exception {
        List<int[]> calls = new ArrayList<>();
        List<String[]> r = BrowseLoader.loadAll(newServer(5000, calls), "d", (rows, loaded, total) -> false);
        assertNull(r);
        assertEquals("叫停之後不再要下一頁", 1, calls.size());
    }

    @Test public void totalLineParsing() {
        assertEquals(7, BrowseLoader.total("F\t1\t2\ta\n#\t7\n"));
        assertEquals(-1, BrowseLoader.total("F\t1\t2\ta\n"));
        assertEquals(-1, BrowseLoader.total(""));
        assertEquals(-1, BrowseLoader.total("#\tabc\n"));
        assertEquals(0, BrowseLoader.total("#\t0\n"));
        assertEquals(0, BrowseLoader.rows("#\t7\n").size());
    }

    private static String[] row(String type, long size, String path, long time) {
        return new String[]{type, String.valueOf(size), path, String.valueOf(time)};
    }

    @Test public void sortModes() {
        List<String[]> rows = new ArrayList<>();
        rows.add(row("F", 10, "d/b.txt", 300));
        rows.add(row("F", 500, "d/A.txt", 100));
        rows.add(row("D", 0, "d/zdir", 50));
        rows.add(row("F", 70, "d/c.txt", 200));
        rows.add(row("D", 0, "d/adir", 400));
        assertEquals("[adir, zdir, A.txt, b.txt, c.txt]", names(BrowseSort.sorted(rows, BrowseSort.NAME)));
        assertEquals("資料夾永遠在前，各自照時間", "[adir, zdir, b.txt, c.txt, A.txt]", names(BrowseSort.sorted(rows, BrowseSort.TIME_DESC)));
        assertEquals("[zdir, adir, A.txt, c.txt, b.txt]", names(BrowseSort.sorted(rows, BrowseSort.TIME_ASC)));
        assertEquals("資料夾沒有大小：照名稱", "[adir, zdir, A.txt, c.txt, b.txt]", names(BrowseSort.sorted(rows, BrowseSort.SIZE_DESC)));
        assertEquals("[adir, zdir, b.txt, c.txt, A.txt]", names(BrowseSort.sorted(rows, BrowseSort.SIZE_ASC)));
    }

    private static String names(List<String[]> rows) {
        List<String> n = new ArrayList<>();
        for (String[] r : rows) n.add(BrowseSort.nameOf(r));
        return n.toString();
    }

    @Test public void timeTextAndMissingTime() {
        assertEquals("", BrowseSort.when(0));
        assertTrue(BrowseSort.when(1_700_000_000_000L).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"));
        assertEquals(0, BrowseSort.timeOf(new String[]{"F", "1", "x"}));   // 舊格式的列沒有時間
    }

    @Test public void serverPagesJoinUpToAllEntriesInNameOrder() throws Exception {
        File root = Files.createTempDirectory("page1").toFile();
        File dir = new File(root, "Big");
        assertTrue(dir.mkdirs());
        for (int i = 0; i < 130; i++) assertTrue(new File(dir, String.format("f%03d.txt", i)).createNewFile());
        assertTrue(new File(dir, "Zdir").mkdir());
        Files.createSymbolicLink(new File(dir, "link").toPath(), root.toPath());   // 符號連結不列
        StringBuilder joined = new StringBuilder();
        int total = -1;
        for (int off = 0; off < 200; off += 50) {
            String page = TransferServer.listPageIn(root, dir, off, 50);
            total = BrowseLoader.total(page);
            joined.append(page.replaceAll("#\\t\\d+\\n$", ""));
        }
        assertEquals("132 個名字（含符號連結，連結本身不列）", 132, total);
        List<String[]> rows = BrowseLoader.rows(joined.toString());
        assertEquals(131, rows.size());
        assertEquals("Big/f000.txt", rows.get(0)[2].replace(File.separatorChar, '/'));
        assertFalse(joined.toString().contains("link"));
        assertEquals("D", rows.get(rows.size() - 1)[0]);   // 依檔名：Zdir 在最後（分頁不先排資料夾）
        // 沒有 n：照舊一次回完整份（資料夾在前、沒有「#」那行）
        String plain = TransferServer.listPageIn(root, dir, 0, 0);
        assertEquals(-1, BrowseLoader.total(plain));
        assertTrue(plain.startsWith("D\t"));
    }

    @Test public void serverPageOutsideRootIsEmpty() throws Exception {
        File root = Files.createTempDirectory("page2").toFile();
        File other = Files.createTempDirectory("page3").toFile();
        assertEquals("", TransferServer.listPageIn(root, other, 0, 10));
    }
}
