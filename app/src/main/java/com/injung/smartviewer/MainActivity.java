package com.injung.smartviewer;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.view.WindowManager;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import android.content.res.Configuration;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import org.json.JSONObject;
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
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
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
public class MainActivity extends Activity implements ReadAloudService.Commands {
    static final String HOST = "appassets.androidplatform.net";
    static final long MAX_BYTES = 200L * 1024 * 1024;
    static final String[] SUPPORTED = {"pdf", "pptx", "docx", "xlsx", "xlsm", "xls", "csv", "ods", "doc", "ppt", "txt"};

    // colours are swapped by applyTheme(); names are kept from v1 (WHITE = main text colour)
    int BG, CARD, WHITE, MUTED;
    final int ACCENT = 0xff2563eb;
    static final String[] THEMES = {"system", "light", "dark"};
    static final String[] THEME_LABELS = {"자동", "밝게", "어둡게"};

    // read-aloud
    TextToSpeech tts;
    boolean ttsReady = false;
    String[] ttsPending;          // {id, text, rate} waiting for the engine to start
    String docKey = "";          // SHA-256 of the open file: same document even if renamed
    String docName = "";
    boolean dimmed = false;
    final Handler handler = new Handler(Looper.getMainLooper());
    Runnable sleepTask;
    MediaRecorder recorder;
    File recFile;
    long recStarted;
    MediaPlayer player;
    String pendingRecId;
    static final int REQ_PICK = 1, REQ_DICTATE = 2, REQ_MIC = 3, REQ_NOTIFY = 4;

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

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        setContentView(root);
        applyTheme(); // needs the window's decor view, so after setContentView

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
        paintChrome();

        ReadAloudService.target = this;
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
        if (tts != null) { tts.shutdown(); tts = null; }
        if (ReadAloudService.target == this) ReadAloudService.target = null;
        ReadAloudService.stop(this);
        worker.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ theme
    SharedPreferences settings() { return getSharedPreferences("settings", 0); }

    String themePref() { return settings().getString("theme", "system"); }

    boolean isDark() {
        String t = themePref();
        if (t.equals("dark")) return true;
        if (t.equals("light")) return false;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    void applyTheme() {
        boolean d = isDark();
        BG = d ? 0xff0b1220 : 0xfff4f6fa;
        CARD = d ? 0xff1e293b : 0xffffffff;
        WHITE = d ? 0xfff8fafc : 0xff0f172a;
        MUTED = d ? 0xff94a3b8 : 0xff64748b;
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(d ? 0 : light, light);
            }
        } else {
            //noinspection deprecation
            w.getDecorView().setSystemUiVisibility(d ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }

    void paintChrome() {
        root.setBackgroundColor(BG);
        title.setTextColor(WHITE);
        status.setTextColor(MUTED);
        homeButton.setTextColor(WHITE);
        homeButton.setBackgroundTintList(ColorStateList.valueOf(CARD));
    }

    void setTheme(String t) {
        settings().edit().putString("theme", t).apply();
        applyTheme();
        paintChrome();
        if (!inDocument) home();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        boolean before = BG == 0xff0b1220;
        applyTheme();
        paintChrome();
        boolean now = isDark();
        if (before != now) {
            if (!inDocument) home();
            else if (web != null) web.evaluateJavascript("document.documentElement.classList.toggle('dark'," + now + ")", null);
        }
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
        openButton.setTextColor(0xffffffff);
        list.addView(openButton, new LinearLayout.LayoutParams(-1, dp(60)));

        TextView kinds = label("PDF · PPTX · DOCX · XLSX · XLS · CSV · TXT\n예전 DOC · PPT는 글자만 표시", 13, MUTED);
        kinds.setGravity(Gravity.CENTER);
        kinds.setPadding(0, dp(10), 0, dp(18));
        list.addView(kinds);

        // theme selector
        LinearLayout themeRow = new LinearLayout(this);
        themeRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tl = label("화면", 15, WHITE);
        tl.setPadding(dp(2), 0, dp(12), 0);
        themeRow.addView(tl);
        String cur = themePref();
        for (int i = 0; i < THEMES.length; i++) {
            final String t = THEMES[i];
            Button b = button(THEME_LABELS[i], v -> setTheme(t));
            boolean on = t.equals(cur);
            b.setBackgroundTintList(ColorStateList.valueOf(on ? ACCENT : CARD));
            b.setTextColor(on ? 0xffffffff : WHITE);
            b.setContentDescription("화면 " + THEME_LABELS[i] + (on ? " (선택됨)" : ""));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
            lp.leftMargin = dp(2);
            lp.rightMargin = dp(2);
            themeRow.addView(b, lp);
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.bottomMargin = dp(18);
        list.addView(themeRow, tlp);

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
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (req == REQ_DICTATE) {
            if (res == RESULT_OK && d != null) {
                ArrayList<String> r = d.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (r != null && !r.isEmpty()) js("window.viewerNotes&&viewerNotes.dictation(" + JSONObject.quote(r.get(0)) + ")");
            }
            return;
        }
        if (req == REQ_PICK && res == RESULT_OK && d != null && d.getData() != null) {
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
        ttsPending = null;
        if (tts != null) tts.stop();
        body.setKeepScreenOn(false);
        ReadAloudService.stop(this);
        stopRecording(false);
        stopPlayer();
        setDim(false);
        setSleepTimer(0);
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
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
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
                        sha.update(b, 0, n);
                    }
                    if (total == 0) throw new IOException("빈 파일이에요.");
                }
                if (type.isEmpty()) type = sniff(file);
                final String key = hex(sha.digest());
                // a comments file exported by this app: import it instead of showing it
                if (type.equals("txt") && file.length() < 8_000_000) {
                    String txt = new String(readAll(file), StandardCharsets.UTF_8);
                    int at = txt.indexOf(NOTES_MARK);
                    if (at >= 0) {
                        final String result = importNotes(txt.substring(at + NOTES_MARK.length()));
                        runOnUiThread(() -> {
                            if (token != generation || isFinishing()) return;
                            home();
                            Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                            status.setText(result);
                        });
                        return;
                    }
                }
                final File ready = file;
                final String t = type;
                file = null;
                runOnUiThread(() -> {
                    if (token != generation || isFinishing()) { ready.delete(); return; }
                    activeFile = ready;
                    activeExt = t;
                    docKey = key;
                    docName = name;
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
        web.setBackgroundColor(isDark() ? 0xff0b1220 : 0xffe7eaf0);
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
                .appendQueryParameter("theme", isDark() ? "dark" : "light")
                .appendQueryParameter("docDark", settings().getString("docDark", "0"))
                .appendQueryParameter("rate", settings().getString("ttsRate", "1"))
                .appendQueryParameter("pos", settings().getString("pos|" + docKey, ""))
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

        @JavascriptInterface public void setPref(String k, String v) {
            if (token != generation || v == null || v.length() > 64) return;
            SharedPreferences.Editor e = settings().edit();
            if (k.equals("pos")) e.putString("pos|" + docKey, v);
            else if (k.equals("docDark") || k.equals("ttsRate")) e.putString(k, v);
            else return;
            e.apply();
        }

        // ---- reader state → notification / lock screen
        @JavascriptInterface public void ttsState(String state, String text) {
            ui(() -> readerState(state, text));
        }

        @JavascriptInterface public void sleepTimer(String minutes) {
            ui(() -> {
                int m = 0;
                try { m = Integer.parseInt(minutes); } catch (NumberFormatException ignored) { }
                setSleepTimer(m);
            });
        }

        @JavascriptInterface public void dim(String on) { ui(() -> setDim("true".equals(on))); }

        // ---- comments
        @JavascriptInterface public String notesLoad() {
            if (token != generation || docKey.isEmpty()) return "[]";
            try {
                File f = notesFile(docKey);
                return f.exists() ? new String(readAll(f), StandardCharsets.UTF_8) : "[]";
            } catch (IOException e) {
                return "[]";
            }
        }

        @JavascriptInterface public void notesSave(String json) {
            if (token != generation || docKey.isEmpty() || json == null || json.length() > 5_000_000) return;
            try {
                File f = notesFile(docKey);
                //noinspection ResultOfMethodCallIgnored
                f.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(f)) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            } catch (IOException ignored) { }
        }

        @JavascriptInterface public String docInfo() {
            try {
                return new JSONObject().put("name", docName).put("hash", docKey).toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface public void dictate() { ui(MainActivity.this::startDictation); }

        @JavascriptInterface public void recStart(String noteId) { ui(() -> startRecording(noteId)); }

        @JavascriptInterface public void recStop() { ui(() -> stopRecording(true)); }

        @JavascriptInterface public void audioPlay(String name) { ui(() -> playAudio(name)); }

        @JavascriptInterface public void audioStop() { ui(MainActivity.this::stopPlayer); }

        @JavascriptInterface public void audioDelete(String name) {
            if (token != generation) return;
            File f = audioFile(name);
            if (f != null) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }

        @JavascriptInterface public void notesExport(String txt, String audio) { ui(() -> exportNotes(txt, audio)); }

        @JavascriptInterface public void ttsSpeak(String id, String text, String rate) {
            ui(() -> speak(id, text, rate));
        }

        @JavascriptInterface public void ttsStop() {
            ui(() -> {
                ttsPending = null;
                if (tts != null) tts.stop();
                body.setKeepScreenOn(false);
            });
        }
    }

    // ------------------------------------------------------------------ read-aloud (phone's own TTS, offline)
    void speak(String id, String text, String rate) {
        body.setKeepScreenOn(!dimmed);
        if (tts == null) {
            ttsPending = new String[]{id, text, rate};
            final int token = generation;
            tts = new TextToSpeech(getApplicationContext(), st -> runOnUiThread(() -> onTtsInit(st, token)));
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String uid) { }
                @Override public void onDone(String uid) { ttsEvent("done", uid, ""); }
                @Override public void onError(String uid) { ttsEvent("error", uid, "읽는 중에 문제가 생겼어요."); }
                @Override public void onError(String uid, int code) { ttsEvent("error", uid, "읽는 중에 문제가 생겼어요. (" + code + ")"); }
            });
            return;
        }
        if (!ttsReady) { ttsPending = new String[]{id, text, rate}; return; }
        float r = 1f;
        try { r = Float.parseFloat(rate); } catch (NumberFormatException ignored) { }
        tts.setSpeechRate(Math.max(.5f, Math.min(r, 2.5f)));
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id);
    }

    void onTtsInit(int st, int token) {
        String[] p = ttsPending;
        ttsPending = null;
        if (st != TextToSpeech.SUCCESS) {
            tts = null;
            if (p != null) ttsEvent("error", p[0], "휴대폰에 음성 엔진이 없어요. 설정 › 일반 › 텍스트 음성 변환을 확인해 주세요.");
            return;
        }
        int lang = tts.setLanguage(Locale.KOREAN);
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (p != null) ttsEvent("error", p[0], "한국어 음성이 설치돼 있지 않아요. 설정 › 일반 › 텍스트 음성 변환에서 한국어 음성을 받아 주세요.");
            ttsReady = true; // still usable for other languages
            return;
        }
        ttsReady = true;
        if (p != null && token == generation) speak(p[0], p[1], p[2]);
    }

    void ttsEvent(String ev, String id, String msg) {
        runOnUiThread(() -> {
            if (web == null) return;
            if (ev.equals("error")) body.setKeepScreenOn(false);
            web.evaluateJavascript("window.viewerTts&&window.viewerTts(" + JSONObject.quote(ev) + "," + JSONObject.quote(id) + "," + JSONObject.quote(msg) + ")", null);
        });
    }

    // ------------------------------------------------------------------ background listening
    void js(String code) {
        if (web != null) web.evaluateJavascript(code, null);
    }

    @Override
    public void onReaderCommand(String cmd) {
        runOnUiThread(() -> js("window.viewerReaderCmd&&viewerReaderCmd(" + JSONObject.quote(cmd) + ")"));
    }

    void readerState(String state, String text) {
        if (state.equals("closed")) {
            ReadAloudService.stop(this);
            setDim(false);
            setSleepTimer(0);
            return;
        }
        boolean playing = state.equals("playing");
        if (playing && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !settings().getBoolean("askedNotify", false)) {
            settings().edit().putBoolean("askedNotify", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }
        String t = text == null ? "" : (text.length() > 120 ? text.substring(0, 120) + "…" : text);
        ReadAloudService.update(this, docName, t, playing);
    }

    void setSleepTimer(int minutes) {
        if (sleepTask != null) handler.removeCallbacks(sleepTask);
        sleepTask = null;
        if (minutes <= 0) return;
        sleepTask = () -> {
            sleepTask = null;
            js("window.viewerReaderCmd&&viewerReaderCmd('sleep')");
        };
        handler.postDelayed(sleepTask, minutes * 60_000L);
    }

    void setDim(boolean on) {
        if (dimmed == on) return;
        dimmed = on;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = on ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(lp);
        body.setKeepScreenOn(!on && tts != null && tts.isSpeaking());
        header.setVisibility(on || immersive ? View.GONE : View.VISIBLE);
        status.setVisibility(on || immersive ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------------ comments: files
    static final String NOTES_MARK = "SDV-NOTES-V1";

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    File notesFile(String hash) { return new File(getFilesDir(), "notes/" + hash + ".json"); }

    File audioDir() {
        File d = new File(getFilesDir(), "notes/audio");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** only plain names created by this app are accepted (no paths) */
    File audioFile(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,80}\\.m4a")) return null;
        return new File(audioDir(), name);
    }

    /** Merge comments from an exported txt into this phone's store. Returns a message for the user. */
    String importNotes(String tail) {
        try {
            int start = tail.indexOf('{'), end = tail.lastIndexOf('}');
            if (start < 0 || end <= start) return "의견 파일을 읽지 못했어요.";
            JSONObject o = new JSONObject(tail.substring(start, end + 1));
            JSONObject doc = o.getJSONObject("doc");
            String hash = doc.optString("hash", "");
            if (!hash.matches("[0-9a-f]{64}")) return "의견 파일을 읽지 못했어요.";
            JSONArray in = o.getJSONArray("notes");
            File f = notesFile(hash);
            JSONArray cur = f.exists() ? new JSONArray(new String(readAll(f), StandardCharsets.UTF_8)) : new JSONArray();
            java.util.HashSet<String> ids = new java.util.HashSet<>();
            for (int i = 0; i < cur.length(); i++) ids.add(cur.getJSONObject(i).optString("id"));
            int added = 0;
            for (int i = 0; i < in.length(); i++) {
                JSONObject n = in.getJSONObject(i);
                if (ids.contains(n.optString("id"))) continue;
                n.put("imported", true);
                n.remove("audio"); // voice memos travel as separate files
                cur.put(n);
                added++;
            }
            //noinspection ResultOfMethodCallIgnored
            f.getParentFile().mkdirs();
            try (OutputStream out = new FileOutputStream(f)) { out.write(cur.toString().getBytes(StandardCharsets.UTF_8)); }
            String name = doc.optString("name", "문서");
            return added == 0 ? "이미 가져온 의견이에요. '" + name + "'을(를) 열면 보여요."
                    : "검토 의견 " + added + "개를 가져왔어요. '" + name + "'을(를) 열면 그 위치에 보여요.";
        } catch (Exception e) {
            return "의견 파일을 읽지 못했어요.";
        }
    }

    static String safeName(String s) {
        String n = s.replaceAll("[^\\p{L}\\p{N} ._-]", "_").trim();
        return n.isEmpty() ? "문서" : (n.length() > 60 ? n.substring(0, 60) : n);
    }

    void exportNotes(String txt, String audioJson) {
        try {
            File dir = new File(getCacheDir(), "exports");
            File[] old = dir.listFiles();
            if (old != null) for (File x : old) //noinspection ResultOfMethodCallIgnored
                x.delete();
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String base = docName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            base = safeName(base);
            ArrayList<Uri> uris = new ArrayList<>();
            File t = new File(dir, base + "_검토의견.txt");
            try (OutputStream o = new FileOutputStream(t)) { o.write(txt.getBytes(StandardCharsets.UTF_8)); }
            uris.add(FileProvider.getUriForFile(this, getPackageName() + ".files", t));
            JSONArray a = new JSONArray(audioJson == null || audioJson.isEmpty() ? "[]" : audioJson);
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.getJSONObject(i);
                File src = audioFile(x.optString("file"));
                if (src == null || !src.exists()) continue;
                File dst = new File(dir, safeName(x.optString("as", src.getName())));
                try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
                    byte[] b = new byte[16384];
                    int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                }
                uris.add(FileProvider.getUriForFile(this, getPackageName() + ".files", dst));
            }
            Intent send;
            if (uris.size() == 1) {
                send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uris.get(0));
            } else {
                send = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            }
            ClipData clip = ClipData.newRawUri("", uris.get(0));
            for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
            send.setClipData(clip);
            send.putExtra(Intent.EXTRA_SUBJECT, docName + " 검토 의견");
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "검토 의견 보내기"));
        } catch (Exception e) {
            js("window.viewerApi&&viewerApi.toast(" + JSONObject.quote("내보내기에 실패했어요: " + e.getMessage()) + ")");
        }
    }

    // ------------------------------------------------------------------ comments: voice
    void startDictation() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "의견을 말씀하세요");
        try {
            startActivityForResult(i, REQ_DICTATE);
        } catch (ActivityNotFoundException e) {
            js("window.viewerNotes&&viewerNotes.voiceError(" + JSONObject.quote("이 휴대폰에는 받아쓰기 기능이 없어요. 녹음을 이용해 주세요.") + ")");
        }
    }

    void startRecording(String noteId) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingRecId = noteId;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        stopRecording(false);
        stopPlayer();
        if (tts != null) tts.stop();
        String name = (docKey.length() > 16 ? docKey.substring(0, 16) : "doc") + "_" + noteId.replaceAll("[^A-Za-z0-9_-]", "") + ".m4a";
        File f = audioFile(name);
        if (f == null) return;
        try {
            MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            r.setAudioSource(MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioEncodingBitRate(64000);
            r.setAudioSamplingRate(44100);
            r.setOutputFile(f.getAbsolutePath());
            r.prepare();
            r.start();
            recorder = r;
            recFile = f;
            recStarted = SystemClockMs();
            js("window.viewerNotes&&viewerNotes.recStarted()");
        } catch (Exception e) {
            recorder = null;
            js("window.viewerNotes&&viewerNotes.voiceError(" + JSONObject.quote("녹음을 시작하지 못했어요.") + ")");
        }
    }

    static long SystemClockMs() { return android.os.SystemClock.elapsedRealtime(); }

    void stopRecording(boolean report) {
        if (recorder == null) return;
        MediaRecorder r = recorder;
        recorder = null;
        long ms = SystemClockMs() - recStarted;
        boolean ok = true;
        try { r.stop(); } catch (Exception e) { ok = false; }
        r.release();
        if (!ok || ms < 500) {
            if (recFile != null) //noinspection ResultOfMethodCallIgnored
                recFile.delete();
            if (report) js("window.viewerNotes&&viewerNotes.voiceError(" + JSONObject.quote("녹음이 너무 짧아요.") + ")");
            return;
        }
        if (report && recFile != null)
            js("window.viewerNotes&&viewerNotes.recDone(" + JSONObject.quote(recFile.getName()) + "," + ms + ")");
    }

    void playAudio(String name) {
        stopPlayer();
        File f = audioFile(name);
        if (f == null || !f.exists()) return;
        try {
            if (tts != null) tts.stop();
            MediaPlayer p = new MediaPlayer();
            p.setDataSource(f.getAbsolutePath());
            p.setOnCompletionListener(mp -> { stopPlayer(); js("window.viewerNotes&&viewerNotes.playDone()"); });
            p.prepare();
            p.start();
            player = p;
        } catch (Exception e) {
            js("window.viewerNotes&&viewerNotes.voiceError(" + JSONObject.quote("음성 메모를 재생하지 못했어요.") + ")");
        }
    }

    void stopPlayer() {
        if (player == null) return;
        try { player.stop(); } catch (Exception ignored) { }
        player.release();
        player = null;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_MIC) {
            String id = pendingRecId;
            pendingRecId = null;
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED && id != null) startRecording(id);
            else js("window.viewerNotes&&viewerNotes.voiceError(" + JSONObject.quote("마이크 권한이 없어서 녹음할 수 없어요. 받아쓰기나 글자로 남겨 주세요.") + ")");
        }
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
