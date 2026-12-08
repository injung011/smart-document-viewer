package com.injung.smartviewer;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.accessibilityservice.AccessibilityService;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

import static org.junit.Assert.assertTrue;

/**
 * Walks through the main screens and saves screenshots to
 * /sdcard/Android/data/com.injung.smartviewer/files/shots so CI can show them.
 */
@RunWith(AndroidJUnit4.class)
public class ScreenshotTest {
    Instrumentation inst = InstrumentationRegistry.getInstrumentation();
    MainActivity a;
    File dir;

    void launch(String theme) {
        inst.getTargetContext().getSharedPreferences("settings", 0).edit()
                .putString("theme", theme).putString("docDark", "0").apply();
        Intent i = new Intent(inst.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        a = (MainActivity) inst.startActivitySync(i);
        dir = a.getExternalFilesDir("shots");
        assertTrue(dir != null && (dir.exists() || dir.mkdirs()));
        inst.waitForIdleSync();
    }

    File sample(String name) throws Exception {
        File f = new File(a.getCacheDir(), name);
        try (InputStream in = inst.getContext().getAssets().open(name); OutputStream out = new FileOutputStream(f)) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        return f;
    }

    void shot(String name) throws Exception {
        SystemClock.sleep(600);
        Bitmap b = inst.getUiAutomation().takeScreenshot();
        if (b == null) return;
        int w = 540, h = Math.round(b.getHeight() * (540f / b.getWidth()));
        Bitmap s = Bitmap.createScaledBitmap(b, w, h, true);
        try (OutputStream out = new FileOutputStream(new File(dir, name + ".jpg"))) {
            s.compress(Bitmap.CompressFormat.JPEG, 70, out);
        }
    }

    String status() {
        String[] s = {""};
        inst.runOnMainSync(() -> s[0] = a.status.getText().toString());
        return s[0];
    }

    void openAndWait(String name) throws Exception {
        File f = sample(name);
        inst.runOnMainSync(() -> a.open(Uri.fromFile(f)));
        long until = SystemClock.elapsedRealtime() + 120000;
        while (SystemClock.elapsedRealtime() < until && !status().contains("확대") && !status().startsWith("열기 실패")) Thread.sleep(200);
        SystemClock.sleep(1500);
    }

    void js(String code) {
        inst.runOnMainSync(() -> { if (a.web != null) a.web.evaluateJavascript(code, null); });
    }

    void longPress(float fx, float fy) {
        int[] loc = new int[2];
        int[] size = new int[2];
        inst.runOnMainSync(() -> { a.body.getLocationOnScreen(loc); size[0] = a.body.getWidth(); size[1] = a.body.getHeight(); });
        float x = loc[0] + size[0] * fx, y = loc[1] + size[1] * fy;
        long t = SystemClock.uptimeMillis();
        touch(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0));
        SystemClock.sleep(800);
        touch(MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
    }

    void drag(float fx0, float fy0, float fx1, float fy1) {
        int[] loc = new int[2];
        int[] size = new int[2];
        inst.runOnMainSync(() -> { a.body.getLocationOnScreen(loc); size[0] = a.body.getWidth(); size[1] = a.body.getHeight(); });
        float x0 = loc[0] + size[0] * fx0, y0 = loc[1] + size[1] * fy0, x1 = loc[0] + size[0] * fx1, y1 = loc[1] + size[1] * fy1;
        long t = SystemClock.uptimeMillis();
        touch(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y0, 0));
        for (int i = 1; i <= 10; i++) {
            touch(MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 10f, y0 + (y1 - y0) * i / 10f, 0));
            SystemClock.sleep(30);
        }
        touch(MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x1, y1, 0));
    }

    void waitStatus(String prefix) throws Exception {
        long until = SystemClock.elapsedRealtime() + 30000;
        while (SystemClock.elapsedRealtime() < until && !status().startsWith(prefix)) Thread.sleep(200);
    }

    /** send as a real finger on the touchscreen */
    void touch(MotionEvent e) {
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        inst.sendPointerSync(e);
        e.recycle();
    }

    void close() {
        inst.runOnMainSync(() -> a.finish());
        SystemClock.sleep(500);
    }

    @Test
    public void lightTheme() throws Exception {
        launch("light");
        shot("01-home-light");
        openAndWait("sample.pptx");
        shot("02-pptx-light");
        js("document.getElementById('more').click()");
        shot("03-menu-light");
        js("document.getElementById('more').click();document.getElementById('speak').click()");
        SystemClock.sleep(1200);
        shot("04-read-aloud-pptx");
        close();
    }

    @Test
    public void commentsAndListening() throws Exception {
        launch("light");
        openAndWait("sample.pdf");
        SystemClock.sleep(2500);
        js("document.getElementById('noteBtn').click()");
        SystemClock.sleep(400);
        drag(0.10f, 0.16f, 0.80f, 0.30f);
        SystemClock.sleep(2000);
        js("document.getElementById('edText').value='제목 색을 더 진하게 해 주세요.'");
        shot("09-comment-editor");
        js("document.getElementById('edSave').click()");
        SystemClock.sleep(800);
        shot("10-comment-marker");
        js("document.getElementById('more').click();document.getElementById('noteListBtn').click()");
        SystemClock.sleep(600);
        shot("11-comment-list");
        js("document.getElementById('nlExport').click()");
        SystemClock.sleep(3000);
        shot("12-share-sheet");
        inst.getUiAutomation().performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        SystemClock.sleep(1000);

        File[] out = new File(a.getCacheDir(), "exports").listFiles();
        assertTrue("exported txt", out != null && out.length >= 1 && out[0].getName().endsWith(".txt"));
        File txt = new File(a.getCacheDir(), "received.txt");
        try (InputStream in = new java.io.FileInputStream(out[0]); OutputStream o = new FileOutputStream(txt)) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
        }
        // pretend this phone never had the comments, then open the received txt
        String hash = a.docKey;
        inst.runOnMainSync(() -> a.home());
        assertTrue(new File(a.getFilesDir(), "notes/" + hash + ".json").delete());
        inst.runOnMainSync(() -> a.open(Uri.fromFile(txt)));
        waitStatus("검토 의견");
        assertTrue(status(), status().startsWith("검토 의견 1개를 가져왔어요"));
        shot("13-import-message");
        openAndWait("sample.pdf");
        SystemClock.sleep(2500);
        shot("14-imported-marker");

        js("document.getElementById('speak').click()");
        SystemClock.sleep(2000);
        inst.getUiAutomation().performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
        SystemClock.sleep(2000);
        shot("15-notification");
        inst.getUiAutomation().performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        SystemClock.sleep(1000);
        js("document.getElementById('ttsListen').click()");
        SystemClock.sleep(1000);
        shot("16-listen-mode");
        close();
    }

    @Test
    public void hangulDocuments() throws Exception {
        launch("light");
        long t0 = SystemClock.elapsedRealtime();
        openAndWait("biz_plan.hwp");
        android.util.Log.i("ScreenshotTest", "HWP opened in " + (SystemClock.elapsedRealtime() - t0) + " ms, status=" + status());
        assertTrue(status(), status().startsWith("HWP · 6쪽"));
        SystemClock.sleep(2500);
        shot("17-hwp");
        inst.runOnMainSync(() -> a.home());
        t0 = SystemClock.elapsedRealtime();
        openAndWait("expense_report.hwpx");
        android.util.Log.i("ScreenshotTest", "HWPX opened in " + (SystemClock.elapsedRealtime() - t0) + " ms, status=" + status());
        assertTrue(status(), status().startsWith("HWPX"));
        SystemClock.sleep(1000);
        shot("18-hwpx");
        js("for(var i=0;i<4;i++)document.getElementById('zoomIn').click()");
        SystemClock.sleep(3000);
        shot("18b-hwpx-zoomed");
        js("document.getElementById('zoomLabel').click()");
        SystemClock.sleep(1500);
        js("document.getElementById('speak').click()");
        SystemClock.sleep(2000);
        shot("19-hwpx-read-aloud");
        close();
    }

    @Test
    public void darkTheme() throws Exception {
        launch("dark");
        shot("05-home-dark");
        openAndWait("sample.pdf");
        SystemClock.sleep(2500);
        shot("06-pdf-dark");
        longPress(0.5f, 0.42f);
        SystemClock.sleep(1500);
        shot("07-long-press-pdf");
        inst.runOnMainSync(() -> a.home());
        openAndWait("sample.docx");
        js("var c=document.getElementById('docDark');c.checked=true;c.dispatchEvent(new Event('change'))");
        shot("08-docx-dark-document");
        close();
    }
}
