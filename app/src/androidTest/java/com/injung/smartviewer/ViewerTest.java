package com.injung.smartviewer;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/** Runs on the CI emulator: opens real files through the offline engine and checks navigation. */
@RunWith(AndroidJUnit4.class)
public class ViewerTest {
    Instrumentation inst;
    MainActivity a;

    @Before
    public void start() {
        inst = InstrumentationRegistry.getInstrumentation();
        Intent intent = new Intent(inst.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        a = (MainActivity) inst.startActivitySync(intent);
    }

    @After
    public void stop() {
        inst.runOnMainSync(() -> a.finish());
    }

    // ---------------------------------------------------------------- fixtures
    File file(String name, byte[] data) throws Exception {
        File f = new File(a.getCacheDir(), name);
        try (FileOutputStream out = new FileOutputStream(f)) { out.write(data); }
        return f;
    }

    static byte[] zip(String[][] entries) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (String[] e : entries) {
                z.putNextEntry(new ZipEntry(e[0]));
                z.write(e[1].getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return b.toByteArray();
    }

    static byte[] docx(String text) throws Exception {
        return zip(new String[][]{
                {"[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>"},
                {"_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>"},
                {"word/document.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p><w:r><w:t>" + text + "</w:t></w:r></w:p></w:body></w:document>"},
        });
    }

    byte[] pdf(int pages) throws Exception {
        PdfDocument doc = new PdfDocument();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            for (int i = 1; i <= pages; i++) {
                PdfDocument.Page p = doc.startPage(new PdfDocument.PageInfo.Builder(300, 400, i).create());
                p.getCanvas().drawText("PDF page " + i, 20, 30, new Paint());
                doc.finishPage(p);
            }
            doc.writeTo(out);
        } finally {
            doc.close();
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- helpers
    String status() {
        String[] s = {""};
        inst.runOnMainSync(() -> s[0] = a.status.getText().toString());
        return s[0];
    }

    void awaitStatus(String prefix) throws Exception {
        long until = SystemClock.elapsedRealtime() + 45000;
        String last = "";
        while (SystemClock.elapsedRealtime() < until) {
            last = status();
            if (last.startsWith(prefix)) return;
            if (last.startsWith("열기 실패")) throw new AssertionError("open failed: " + last);
            Thread.sleep(150);
        }
        throw new AssertionError("timed out waiting for '" + prefix + "', status was '" + last + "'");
    }

    void open(File f) {
        inst.runOnMainSync(() -> a.open(Uri.fromFile(f)));
    }

    void backToHome() {
        inst.runOnMainSync(() -> a.onBackPressed());
        long until = SystemClock.elapsedRealtime() + 5000;
        boolean[] in = {true};
        while (SystemClock.elapsedRealtime() < until) {
            inst.runOnMainSync(() -> in[0] = a.inDocument);
            if (!in[0]) break;
            SystemClock.sleep(100);
        }
        inst.runOnMainSync(() -> {
            assertFalse(a.inDocument);
            assertNull(a.web);
            assertNull(a.activeFile);
            assertEquals("스마트 문서 뷰어", a.title.getText().toString());
        });
    }

    // ---------------------------------------------------------------- tests
    @Test
    public void pdfOpensWithPageCountAndBackGoesHome() throws Exception {
        open(file("t.pdf", pdf(3)));
        awaitStatus("PDF · 3쪽");
        inst.runOnMainSync(() -> {
            assertNotNull(a.web);
            assertEquals("t.pdf", a.title.getText().toString());
        });
        backToHome();
    }

    @Test
    public void docxRendersOffline() throws Exception {
        open(file("t.docx", docx("테스트 문서 &amp; 표")));
        awaitStatus("DOCX");
        backToHome();
    }

    @Test
    public void csvAndTextOpen() throws Exception {
        open(file("t.csv", "이름,금액\n홍길동,1000\n".getBytes(StandardCharsets.UTF_8)));
        awaitStatus("CSV");
        backToHome();
        open(file("t.txt", "한글 텍스트".getBytes(StandardCharsets.UTF_8)));
        awaitStatus("TXT");
        backToHome();
    }

    @Test
    public void wrongExtensionIsDetectedFromContent() throws Exception {
        // a PDF saved with a misleading name still opens
        open(file("scan.unknown", pdf(1)));
        awaitStatus("PDF");
        backToHome();
    }

    @Test
    public void brokenFileShowsErrorNotCrash() throws Exception {
        open(file("broken.pptx", new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
        long until = SystemClock.elapsedRealtime() + 45000;
        while (SystemClock.elapsedRealtime() < until && !status().startsWith("열기 실패")) Thread.sleep(150);
        assertTrue(status().startsWith("열기 실패"));
        backToHome();
    }

    @Test
    public void importMergesCommentsOnce() throws Exception {
        String hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        File store = new File(a.getFilesDir(), "notes/" + hash + ".json");
        //noinspection ResultOfMethodCallIgnored
        store.delete();
        String data = "{\"v\":1,\"doc\":{\"name\":\"x.pdf\",\"hash\":\"" + hash + "\"},\"notes\":[{\"id\":\"n1\",\"page\":2,\"rect\":[0.1,0.2,0.3,0.1],\"text\":\"의견\"}]}";
        String txt = "[스마트 문서 뷰어 · 검토 의견]\n의견 1 · 2쪽\n\nSDV-NOTES-V1\n" + data;
        File f = file("의견.txt", txt.getBytes(StandardCharsets.UTF_8));
        open(f);
        awaitStatus("검토 의견 1개를 가져왔어요");
        assertTrue(store.exists());
        open(f); // second time: nothing new
        awaitStatus("이미 가져온 의견");
    }

    @Test
    public void homeCancelsWhileLoading() throws Exception {
        File f = file("big.pdf", pdf(40));
        inst.runOnMainSync(() -> {
            a.open(Uri.fromFile(f));
            a.home();
            assertFalse(a.inDocument);
        });
        Thread.sleep(1500);
        inst.runOnMainSync(() -> {
            assertFalse(a.inDocument);
            assertNull(a.web);
            assertEquals("스마트 문서 뷰어", a.title.getText().toString());
        });
    }
}
