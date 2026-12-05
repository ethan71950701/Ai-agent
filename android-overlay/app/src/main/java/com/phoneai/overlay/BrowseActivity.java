package com.phoneai.overlay;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

/** 直接瀏覽已配對裝置（電腦或另一台手機）的資料夾：點資料夾進去，點檔案就接收到這支手機。 */
public class BrowseActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TransferStore.Peer peer;
    private TransferClient client;
    private String path = "";
    private long tapAt;        // 點下去的時間（量從點到畫面出現的總時間）
    private boolean loading;   // 讀取中不接受重複點擊，避免同時發好幾個請求而慢、亂序
    private TextView where, status;
    private LinearLayout list;
    private final BrowseCache cache = new BrowseCache();
    private PullRefresh pull;
    private String shownPath;
    private List<String[]> shownRows;
    private boolean pullPending;   // 這一次讀取是下拉觸發的：讀完要把圓圈收回去
    private int sortMode;          // BrowseSort.NAME…：讀完全部之後才排（一頁一頁讀的時候先照對方給的順序顯示）
    private com.google.android.material.button.MaterialButton sortBtn;
    private List<String[]> curRows;   // 目前這個資料夾讀完的完整清單（換排序時重排用）
    private int rendered;             // 畫面上已經畫出幾張卡片
    private static final int RENDER_BATCH = 300;

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (pull != null) {
            int r = pull.handle(ev);
            if (r == PullRefresh.JUST_STARTED) {   // 剛開始下拉：先取消底下（清單、卡片）的觸控，再自己接手
                android.view.MotionEvent cancel = android.view.MotionEvent.obtain(ev);
                cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                return true;
            }
            if (r == PullRefresh.CONSUMED) return true;
        }
        return super.dispatchTouchEvent(ev);
    }
    private int navSeq;   // 每次換資料夾加一：舊的讀取回來時如果已經不是目前這次，就只存暫存、不畫面
    private android.window.OnBackInvokedCallback backCb;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String pid = getIntent().getStringExtra("peer_id");
        for (TransferStore.Peer p : TransferStore.peers(this)) if (p.id.equals(pid)) peer = p;
        if (peer == null) {
            finish();
            return;
        }
        LinearLayout[] c = new LinearLayout[1];
        android.view.View root = Ui.screen(this, peer.name, true, c);
        setContentView(root);
        if (root instanceof android.view.ViewGroup && ((android.view.ViewGroup) root).getChildAt(0) instanceof com.google.android.material.appbar.AppBarLayout) {
            pull = new PullRefresh(this, (android.view.ViewGroup) root, Ui.scroller(root),
                    (com.google.android.material.appbar.AppBarLayout) ((android.view.ViewGroup) root).getChildAt(0),
                    () -> { if (loading) { pull.done(); return; } pullPending = true; load(path, true); });   // 從最上面往下拉：重新讀這個資料夾
        }
        Ui.enterSpring(this);
        LinearLayout box = c[0];

        LinearLayout top = Ui.card(this, box);
        where = Ui.body(this, "");
        top.addView(where);
        Ui.buttons(this, top, Ui.tonal(this, L.t("上一層"), v -> load(parentOf(path))),
                Ui.tonal(this, L.t("搜尋這台"), v -> { Ui.rememberTap(v); startActivity(new Intent(this, FileSearchActivity.class).putExtra("peer_id", peer.id)); }));
        sortMode = getSharedPreferences("cfg", MODE_PRIVATE).getInt("browse_sort", BrowseSort.NAME);
        if (sortMode < 0 || sortMode >= BrowseSort.COUNT) sortMode = BrowseSort.NAME;
        sortBtn = Ui.tonal(this, sortLabel(), v -> chooseSort());
        Ui.buttons(this, top, sortBtn);
        status = Ui.body(this, "");
        status.setLines(2);   // 剛好兩行（不多不少）
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);   // 太長就截掉尾巴，不要多出第三行把清單往下推   // 固定留兩行高：狀態文字（毫秒數）的字數一變就可能少一行或多一行，下面的清單會跟著往上、往下跳
        box.addView(status);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);
        load("");
    }

    /** 上一層：「C:/Users」→「C:/」→「」（磁碟列表）；手機的「Download/PhoneAI」→「Download」→「」。 */
    static String parentOf(String p) {
        if (p == null || p.isEmpty()) return "";
        String s = p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        int i = s.lastIndexOf('/');
        if (i < 0) return "";
        String par = s.substring(0, i);
        if (par.isEmpty()) return "/";
        if (par.length() == 2 && par.charAt(1) == ':') return par + "/";
        return par;
    }

    private void load(String target) { load(target, false); }

    /** force＝重新整理：不看暫存，一定重新讀。 */
    private void load(String target, boolean force) {
        BrowseCache.Page hit = force ? null : cache.get(target);
        if (hit != null) {   // 讀過的資料夾（含返回上一層）直接顯示，不用再問對方
            navSeq++;
            loading = false;
            show(target, hit.rows);
            boolean fresh = BrowseCache.fresh(hit, System.currentTimeMillis());
            status.setText(rows0(hit).isEmpty() ? L.t("這個資料夾是空的") : "");
            status.setText(status.getText() + (status.getText().length() > 0 ? "　" : "") + L.t("（暫存的內容") + (fresh ? "" : L.t("，背景更新中")) + L.t("；從最上面往下拉可重新讀取）"));
            if (!fresh) refreshQuietly(target, hit.rows);
            return;
        }
        if (loading) return;
        loading = true;
        final int seq = ++navSeq;
        tapAt = System.currentTimeMillis();
        if (!pullPending) status.setText(L.t("讀取中…"));   // 下拉重新整理時圓圈就是「讀取中」，不要改文字（換行數一變，清單會跳一下）
        final long t0 = System.currentTimeMillis();
        ui.postDelayed(() -> {   // 60 秒還沒讀完：不要一直轉，告訴使用者可能的原因，可以再試一次（下拉重新整理）
            if (seq != navSeq || !loading) return;
            loading = false;
            navSeq++;
            if (pullPending && pull != null) { pullPending = false; pull.done(() -> { }); } else pullPending = false;
            status.setText(L.t("讀太久了，可能連不上對方：請確認對方手機有電、有網路、沒被系統關掉背景（設定 → 權限與其他 → 保活檢查），再下拉重新整理。"));
        }, 60000);
        new Thread(() -> {
            try {
                if (client == null) client = FileTools.clientFor(this, peer);
                final TransferClient cl = client;
                final long t1 = System.currentTimeMillis();
                final boolean[] firstShown = {false};
                final long[] peerMs = {0, 0, 0};   // 對方自己說花了幾毫秒（加總）、請求次數、有沒有回報（舊版、電腦版不回報）
                List<String[]> rows = BrowseLoader.loadAll((pth, off, n) -> {
                    String page = cl.listPage(pth, off, n);
                    long took = cl.lastTookMs();
                    peerMs[1]++;
                    if (took >= 0) { peerMs[0] += took; peerMs[2] = 1; }
                    return page;
                }, target, (pageRows, loaded, total) -> {
                    if (seq != navSeq) return false;   // 使用者已經去別的資料夾：不用再讀了
                    if (total > loaded) {   // 還有後面的頁：先把讀到的顯示出來（下拉重讀時不動畫面，等全部讀完再換）
                        final List<String[]> copy = new java.util.ArrayList<>(pageRows);
                        ui.post(() -> showPartial(seq, target, copy, loaded, total, firstShown));
                    }
                    return true;
                });
                if (rows == null) return;
                cache.put(target, rows, System.currentTimeMillis());
                String timing = L.t("（連線 ") + (t1 - t0) + L.t(" 毫秒，讀取 ") + (System.currentTimeMillis() - t1) + L.t(" 毫秒")
                        + (peerMs[2] == 1 ? L.t("，其中對方處理 ") + peerMs[0] + L.t(" 毫秒") : "")
                        + (peerMs[1] > 1 ? L.t("，分 ") + peerMs[1] + L.t(" 次讀") : "") + L.t("）");
                ui.post(() -> {
                    if (seq != navSeq) return;   // 讀的時候使用者已經按返回、去別的資料夾了
                    loading = false;
                    final Runnable apply = () -> {
                        if (seq != navSeq) return;   // 等圓圈收完的這段時間，使用者又去了別的地方
                        show(target, rows);
                        long total = System.currentTimeMillis() - tapAt;   // 含主執行緒排隊與畫面繪製
                        status.setText(status.getText() + " " + timing + L.t("，從點到出現共 ") + total + L.t(" 毫秒"));
                    };
                    if (pullPending && pull != null) { pullPending = false; pull.done(apply); }   // 下拉重讀：等圓圈收完、畫面靜止了才更新文字與清單（拉著的時候改版面會讓清單瞬間跳回最上面又回來）
                    else { pullPending = false; apply.run(); }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (seq != navSeq) return;
                    loading = false;
                    final String msg = L.t("讀取失敗：") + e.getMessage();
                    if (pullPending && pull != null) { pullPending = false; pull.done(() -> status.setText(msg)); }
                    else { pullPending = false; status.setText(msg); }
                });
            }
        }).start();
    }

    private static List<String[]> rows0(BrowseCache.Page e) { return e.rows; }

    /** 暫存已經放了一陣子：先顯示舊的，背景再讀一次；內容有變而且人還在這個資料夾才重畫。 */
    private void refreshQuietly(final String target, final List<String[]> old) {
        final TransferClient cl = client;
        if (cl == null) return;
        new Thread(() -> {
            try {
                List<String[]> rows = BrowseLoader.loadAll((pth, off, n) -> cl.listPage(pth, off, n), target, (r, loaded, total) -> true);
                if (rows == null) return;
                cache.put(target, rows, System.currentTimeMillis());
                if (!BrowseCache.same(old, rows)) ui.post(() -> { if (target.equals(path) && !loading) { show(target, rows); status.setText(L.t("（內容有更新）")); } });
            } catch (Exception ignored) { }   // 背景更新失敗就維持顯示暫存的
        }).start();
    }

    /** 返回鍵：不在最上層就回上一個資料夾（不是離開這一頁）；在最上層才離開。預測返回要自己註冊，而且要壓過頁面預設的那個。 */
    private void updateBackHandler() {
        android.window.OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        boolean needed = !path.isEmpty();
        if (needed && backCb == null) {
            backCb = () -> { loading = false; load(parentOf(path)); };   // 讀取中按返回也要能退（舊的讀取回來會因為 navSeq 不一樣被丟掉）
            d.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, backCb);
        } else if (!needed && backCb != null) {
            d.unregisterOnBackInvokedCallback(backCb);
            backCb = null;
        }
    }

    /** 還沒讀完時先顯示已經讀到的（第一頁讀到就顯示，後面的一頁一頁補上去）；下拉重讀或背景更新時不動畫面。 */
    private void showPartial(int seq, String target, List<String[]> pageRows, int loaded, int total, boolean[] started) {
        if (seq != navSeq || !loading) return;
        status.setText(L.t("讀取中… ") + loaded + " / " + total + L.t(" 項"));
        if (pullPending) return;
        if (!started[0]) {
            started[0] = true;
            path = target;
            updateBackHandler();
            where.setText(L.t("位置：") + (target.isEmpty() ? L.t("（最上層）") : target));
            shownPath = null;     // 讀完後一定重畫（會排序）
            shownRows = null;
            curRows = null;
            list.removeAllViews();
            rendered = 0;
        }
        for (String[] r : pageRows) {
            if (rendered >= RENDER_BATCH) break;   // 太多的先不畫，讀完排序之後再用「顯示更多」
            addRowCard(r);
            rendered++;
        }
    }

    private void show(String target, List<String[]> rows) {
        path = target;
        updateBackHandler();
        where.setText(L.t("位置：") + (target.isEmpty() ? L.t("（最上層）") : target));
        status.setText(rows.isEmpty() ? L.t("這個資料夾是空的") : "");
        curRows = rows;
        List<String[]> sorted = BrowseSort.sorted(rows, sortMode);
        if (target.equals(shownPath) && BrowseCache.same(sorted, shownRows)) return;   // 重新整理後內容沒變：清單原封不動，不重建（重建會讓畫面瞬間閃一下）
        shownPath = target;
        shownRows = sorted;
        list.removeAllViews();
        rendered = 0;
        renderMore(sorted);
    }

    /** 一次只畫一批（幾千個卡片一起畫會卡）；剩下的放在最後一張「顯示更多」。 */
    private void renderMore(List<String[]> remaining) {
        int n = Math.min(RENDER_BATCH, remaining.size());
        for (int i = 0; i < n; i++) { addRowCard(remaining.get(i)); rendered++; }
        if (remaining.size() > n) {
            final List<String[]> rest = new java.util.ArrayList<>(remaining.subList(n, remaining.size()));
            LinearLayout more = Ui.card(this, list);
            more.setClickable(true);
            more.setBackground(rippleBackground());
            more.addView(Ui.body(this, L.t("顯示更多（還有 ") + rest.size() + L.t(" 項）")));
            more.setOnClickListener(v -> { list.removeView(more); renderMore(rest); });
        }
    }

    private void addRowCard(String[] r) {
        final boolean folder = "D".equals(r[0]);
        final String name = BrowseSort.nameOf(r);
        LinearLayout card = Ui.card(this, list);
        card.setClickable(true);
        card.setBackground(rippleBackground());          // 按下去會有水波紋，知道有按到

        TextView t = Ui.body(this, (folder ? L.t("📁 ") : L.t("📄 ")) + name);
        t.setTextSize(16);
        t.setPadding(0, 0, 0, 0);
        card.addView(t);
        String when = BrowseSort.when(BrowseSort.timeOf(r));
        String info = folder ? when : TransferStore.size(BrowseSort.sizeOf(r)) + (when.isEmpty() ? "" : "　" + when);
        if (!info.isEmpty()) card.addView(Ui.body(this, info));
        card.setOnClickListener(v -> {
            if (folder) load(r[2]);
            else confirmReceive(r[2], name);
        });
    }

    private String sortLabel() { return L.t("排序：") + sortName(sortMode); }

    private static String sortName(int mode) {
        switch (mode) {
            case BrowseSort.TIME_DESC: return L.t("修改時間（新到舊）");
            case BrowseSort.TIME_ASC: return L.t("修改時間（舊到新）");
            case BrowseSort.SIZE_DESC: return L.t("大小（大到小）");
            case BrowseSort.SIZE_ASC: return L.t("大小（小到大）");
            default: return L.t("名稱");
        }
    }

    private void chooseSort() {
        String[] names = new String[BrowseSort.COUNT];
        for (int i = 0; i < names.length; i++) names[i] = sortName(i);
        new MaterialAlertDialogBuilder(this).setTitle(L.t("排序方式"))
                .setSingleChoiceItems(names, sortMode, (d, which) -> {
                    d.dismiss();
                    sortMode = which;
                    getSharedPreferences("cfg", MODE_PRIVATE).edit().putInt("browse_sort", which).apply();
                    sortBtn.setText(sortLabel());
                    if (!loading && curRows != null) show(path, curRows);   // 讀取中就只記下來，讀完會照這個排
                }).show();
    }

    private android.graphics.drawable.Drawable rippleBackground() {
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        return getResources().getDrawable(tv.resourceId, getTheme());
    }

    private void confirmReceive(String remote, String name) {
        new MaterialAlertDialogBuilder(this).setMessage(L.t("接收「") + name + L.t("」到這支手機的「下載/PhoneAI」？"))
                .setPositiveButton(L.t("接收"), (d, w) -> new Thread(() -> {
                    try {
                        String saved = FileTools.fetch(this, peer, remote);
                        if (saved != null) ui.post(() -> Toast.makeText(this, L.t("已接收：") + saved, Toast.LENGTH_LONG).show());
                    } catch (Exception e) {
                        ui.post(() -> Toast.makeText(this, L.t("接收失敗：") + e.getMessage(), Toast.LENGTH_LONG).show());
                    }
                }).start())
                .setNegativeButton(L.t("取消"), null).show();
    }
}
