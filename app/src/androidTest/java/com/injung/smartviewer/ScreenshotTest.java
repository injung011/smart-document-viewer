package com.injung.smartviewer;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.SystemClock;
import android.view.MotionEvent;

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
        long until = SystemClock.elapsedRealtime() + 45000;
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
        inst.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0));
        SystemClock.sleep(800);
        inst.sendPointerSync(MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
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
