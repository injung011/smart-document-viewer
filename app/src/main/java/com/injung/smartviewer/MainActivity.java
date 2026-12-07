package com.injung.smartviewer;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.webkit.WebViewAssetLoader;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Native shell: picks/receives files, copies them to private cache, and hands them to the
 * offline rendering engine (assets/viewer) running in a WebView. The app has no INTERNET
 * permission and every non-local request from the WebView is refused.
 */
public class MainActivity extends Activity {
    static final String HOST = "appassets.androidplatform.net";
    static final long MAX_BYTES = 200L * 1024 * 1024;
    static final String[] SUPPORTED = {"pdf", "pptx", "docx", "xlsx", "xlsm", "xls", "csv", "ods", "doc", "ppt", "txt"};

    final int BG = 0xff101827, CARD = 0xff1e293b, WHITE = 0xfff8fafc, MUTED = 0xff94a3b8, ACCENT = 0xff2563eb;

    LinearLayout root, header;
    FrameLayout body;
    TextView title, status;
    Button openButton, homeButton;
    WebView web;
    volatile File activeFile;
    String activeExt;
    boolean inDocument = false, immersive = false;

    final ExecutorService worker = Executors.newSingleThreadExecutor();
    Future<?> task;
    int generation = 0;

    // ------------------------------------------------------------------ lifecycle
    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        setContentView(root);

        header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(6), dp(8), dp(6));
        homeButton = button("‹ 홈", v -> home());
        header.addView(homeButton, new LinearLayout.LayoutParams(-2, dp(44)));
        title = label("스마트 문서 뷰어", 18, WHITE);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);

        status = label("", 12, MUTED);
        status.setPadding(dp(16), 0, dp(16), dp(4));
        root.addView(status);

        body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        home();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    void handleIntent(Intent i) {
        if (i == null) return;
        Uri u = null;
        if (Intent.ACTION_VIEW.equals(i.getAction())) u = i.getData();
        else if (Intent.ACTION_SEND.equals(i.getAction())) u = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u != null) open(u);
    }

    @Override
    public void onBackPressed() {
        if (web != null && inDocument) {
            // let the viewer close its slideshow first
            web.evaluateJavascript("window.viewerBack&&window.viewerBack()", r -> {
                if (!"true".equals(r)) home();
            });
        } else if (inDocument) {
            home();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        cancel();
        worker.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ small UI helpers
    int dp(int n) { return (int) (n * getResources().getDisplayMetrics().density + .5f); }

    TextView label(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(dp(8), dp(6), dp(8), dp(6));
        return t;
    }

    Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(WHITE);
        b.setTextSize(15);
        b.setBackgroundTintList(ColorStateList.valueOf(CARD));
        b.setOnClickListener(l);
        return b;
    }

    View card(String name, String sub, View.OnClickListener l) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(12));
        c.setBackground(g);
        TextView n = label(name, 16, WHITE);
        n.setPadding(0, 0, 0, dp(2));
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        c.addView(n);
        TextView s = label(sub, 12, MUTED);
        s.setPadding(0, 0, 0, 0);
        c.addView(s);
        c.setOnClickListener(l);
        c.setClickable(true);
        return c;
    }

    // ------------------------------------------------------------------ home screen
    void home() {
        cancel();
        inDocument = false;
        setFullScreen(false);
        homeButton.setVisibility(View.GONE);
        title.setText("스마트 문서 뷰어");
        title.setTextSize(22);
        status.setText("인터넷 없이 내 휴대폰 안에서만 열어요");

        ScrollView sc = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(8), dp(16), dp(24));

        openButton = button("파일 열기", v -> pick());
        openButton.setTextSize(17);
        openButton.setBackgroundTintList(ColorStateList.valueOf(ACCENT));
        list.addView(openButton, new LinearLayout.LayoutParams(-1, dp(60)));

        TextView kinds = label("PDF · PPTX · DOCX · XLSX · XLS · CSV · TXT\n예전 DOC · PPT는 글자만 표시", 13, MUTED);
        kinds.setGravity(Gravity.CENTER);
        kinds.setPadding(0, dp(10), 0, dp(18));
        list.addView(kinds);

        TextView rt = label("최근 문서", 15, WHITE);
        rt.setPadding(dp(2), 0, 0, dp(8));
        list.addView(rt);
        List<String[]> recent = recent();
        if (recent.isEmpty()) {
            list.addView(label("아직 연 문서가 없어요. 다른 앱에서 문서를 누르고 '스마트 문서 뷰어'를 골라도 돼요.", 14, MUTED));
        } else {
            for (String[] r : recent) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = dp(8);
                list.addView(card(r[0], ext(r[0]).toUpperCase(Locale.ROOT), v -> open(Uri.parse(r[1]))), lp);
            }
        }
        sc.addView(list);
        body.addView(sc);
    }

    void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/pdf", "text/plain", "text/csv", "text/comma-separated-values",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.ms-excel", "application/msword", "application/vnd.ms-powerpoint",
                "application/vnd.oasis.opendocument.spreadsheet", "application/octet-stream"});
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, 1);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (req == 1 && res == RESULT_OK && d != null && d.getData() != null) {
            Uri u = d.getData();
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { }
            open(u);
        }
    }

    // ------------------------------------------------------------------ recent list (5 items)
    List<String[]> recent() {
        List<String[]> out = new ArrayList<>();
        SharedPreferences p = getPreferences(0);
        for (int i = 0; i < 5; i++) {
            String n = p.getString("name" + i, null), u = p.getString("uri" + i, null);
            if (n != null && u != null) out.add(new String[]{n, u});
        }
        return out;
    }

    void remember(Uri u, String name) {
        // only content we can reopen later is worth listing
        if (!"content".equals(u.getScheme())) return;
        List<String[]> r = recent();
        for (int i = r.size() - 1; i >= 0; i--) if (r.get(i)[1].equals(u.toString())) r.remove(i);
        r.add(0, new String[]{name, u.toString()});
        SharedPreferences.Editor e = getPreferences(0).edit();
        for (int i = 0; i < 5; i++) {
            if (i < r.size()) e.putString("name" + i, r.get(i)[0]).putString("uri" + i, r.get(i)[1]);
            else e.remove("name" + i).remove("uri" + i);
        }
        e.apply();
    }

    // ------------------------------------------------------------------ opening
    void clearBody() {
        body.removeAllViews();
        if (web != null) {
            web.stopLoading();
            web.removeJavascriptInterface("Android");
            web.destroy();
            web = null;
        }
    }

    void cancel() {
        generation++;
        if (task != null) task.cancel(true);
        task = null;
        clearBody();
        if (activeFile != null) {
            //noinspection ResultOfMethodCallIgnored
            activeFile.delete();
            activeFile = null;
        }
    }

    void loading(String msg) {
        clearBody();
        ProgressBar p = new ProgressBar(this);
        body.addView(p, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        status.setText(msg);
    }

    static String ext(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        int k = n.lastIndexOf('.');
        return k < 0 ? "" : n.substring(k + 1);
    }

    String displayName(Uri u) {
        String name = u.getLastPathSegment();
        try (Cursor q = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) name = q.getString(0);
        } catch (Exception ignored) { }
        return name == null ? "문서" : name;
    }

    String detectType(Uri u, String name) {
        String e = ext(name);
        for (String s : SUPPORTED) if (s.equals(e)) return e;
        String m = getContentResolver().getType(u);
        if (m == null) return "";
        if (m.equals("application/pdf")) return "pdf";
        if (m.contains("presentationml")) return "pptx";
        if (m.contains("wordprocessingml")) return "docx";
        if (m.contains("spreadsheetml")) return "xlsx";
        if (m.equals("application/vnd.ms-powerpoint")) return "ppt";
        if (m.equals("application/msword")) return "doc";
        if (m.equals("application/vnd.ms-excel")) return "xls";
        if (m.contains("opendocument.spreadsheet")) return "ods";
        if (m.contains("csv")) return "csv";
        if (m.startsWith("text/")) return "txt";
        return ""; // let the engine sniff the bytes (PDF / ZIP / OLE)
    }

    void open(Uri uri) {
        cancel();
        inDocument = true;
        homeButton.setVisibility(View.VISIBLE);
        title.setTextSize(16);
        title.setText("문서");
        loading("파일 가져오는 중… (홈을 누르면 취소)");
        final int token = generation;
        task = worker.submit(() -> {
            File file = null;
            try {
                String name = displayName(uri);
                String type = detectType(uri, name);
                file = File.createTempFile("doc-", ".bin", getCacheDir());
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(file)) {
                    if (in == null) throw new IOException("파일을 읽을 수 없어요.");
                    byte[] b = new byte[64 * 1024];
                    long total = 0;
                    int n;
                    while ((n = in.read(b)) != -1) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                        total += n;
                        if (total > MAX_BYTES) throw new IOException("파일이 너무 커요 (200MB 초과).");
                        out.write(b, 0, n);
                    }
                    if (total == 0) throw new IOException("빈 파일이에요.");
                }
                if (type.isEmpty()) type = sniff(file);
                final File ready = file;
                final String t = type;
                file = null;
                runOnUiThread(() -> {
                    if (token != generation || isFinishing()) { ready.delete(); return; }
                    activeFile = ready;
                    activeExt = t;
                    title.setText(name);
                    remember(uri, name);
                    showViewer();
                });
            } catch (Exception | OutOfMemoryError e) {
                fail(token, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } finally {
                if (file != null) //noinspection ResultOfMethodCallIgnored
                    file.delete();
            }
        });
    }

    static String sniff(File f) throws IOException {
        byte[] h = new byte[8];
        try (InputStream in = new FileInputStream(f)) {
            if (in.read(h) < 4) throw new IOException("지원하지 않는 파일이에요.");
        }
        if (h[0] == '%' && h[1] == 'P' && h[2] == 'D' && h[3] == 'F') return "pdf";
        if (h[0] == 'P' && h[1] == 'K') {
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(f)) {
                if (z.getEntry("ppt/presentation.xml") != null) return "pptx";
                if (z.getEntry("word/document.xml") != null) return "docx";
                if (z.getEntry("xl/workbook.xml") != null) return "xlsx";
            }
        }
        throw new IOException("파일 이름으로 종류를 알 수 없어요. 이름 끝에 .pdf, .pptx 같은 확장자가 있어야 해요.");
    }

    void fail(int token, String msg) {
        runOnUiThread(() -> {
            if (token != generation || isFinishing()) return;
            clearBody();
            status.setText("열기 실패");
            ScrollView sc = new ScrollView(this);
            TextView t = label("문서를 열 수 없어요.\n\n" + msg + "\n\n위의 ‹ 홈 버튼으로 돌아갈 수 있어요.", 16, WHITE);
            t.setPadding(dp(20), dp(20), dp(20), dp(20));
            sc.addView(t);
            body.addView(sc);
        });
    }

    // ------------------------------------------------------------------ viewer WebView
    void showViewer() {
        clearBody();
        status.setText("문서 그리는 중…");
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/doc/", path -> {
                    try {
                        if (activeFile == null || !path.startsWith("current")) return null;
                        return new WebResourceResponse("application/octet-stream", null, new FileInputStream(activeFile));
                    } catch (IOException e) {
                        return null;
                    }
                })
                .build();

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);           // zoom is handled by the engine so it stays sharp
        s.setBuiltInZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setTextZoom(100);
        web.setBackgroundColor(0xffe7eaf0);
        web.addJavascriptInterface(new Bridge(generation), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                WebResourceResponse res = loader.shouldInterceptRequest(r.getUrl());
                if (res != null) return res;
                // nothing leaves the phone
                return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked", null, new ByteArrayInputStream(new byte[0]));
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return true; // never navigate away (links inside documents are ignored)
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                if (web == v) {
                    body.removeView(v);
                    web = null;
                    v.destroy();
                    setFullScreen(false);
                    fail(generation, "문서가 너무 크거나 복잡해서 표시가 중단됐어요.");
                } else {
                    v.destroy();
                }
                return true;
            }
        });
        body.addView(web, new FrameLayout.LayoutParams(-1, -1));
        Uri url = new Uri.Builder().scheme("https").authority(HOST).path("/assets/viewer/index.html")
                .appendQueryParameter("src", "/doc/current")
                .appendQueryParameter("ext", activeExt == null ? "" : activeExt)
                .build();
        web.loadUrl(url.toString());
    }

    /** Called from viewer.js. Every call is checked against the document it was created for. */
    final class Bridge {
        final int token;
        Bridge(int token) { this.token = token; }

        void ui(Runnable r) { runOnUiThread(() -> { if (token == generation && !isFinishing()) r.run(); }); }

        @JavascriptInterface public void status(String s) { ui(() -> status.setText(s)); }

        @JavascriptInterface public void loaded(String kind, String pages) {
            ui(() -> {
                String k = kind.toUpperCase(Locale.ROOT);
                if (k.equals("SHEET")) k = activeExt == null ? "표" : activeExt.toUpperCase(Locale.ROOT);
                int n = 0;
                try { n = Integer.parseInt(pages); } catch (NumberFormatException ignored) { }
                status.setText(k + (n > 1 ? " · " + n + (k.equals("PPTX") || k.equals("PPT") ? "장" : "쪽") : "") + " · 두 손가락으로 확대");
            });
        }

        @JavascriptInterface public void error(String msg) { ui(() -> status.setText("열기 실패: " + msg)); }

        @JavascriptInterface public void immersive(String on) { ui(() -> setFullScreen("true".equals(on))); }
    }

    void setFullScreen(boolean on) {
        if (immersive == on) return;
        immersive = on;
        header.setVisibility(on ? View.GONE : View.VISIBLE);
        status.setVisibility(on ? View.GONE : View.VISIBLE);
        setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                if (on) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    c.show(WindowInsets.Type.systemBars());
                }
            }
        } else {
            //noinspection deprecation
            getWindow().getDecorView().setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    : 0);
        }
    }
}
