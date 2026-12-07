package com.injung.smartviewer;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.graphics.pdf.PdfDocument;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.zip.*;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public class ViewerTest {
 byte[] fixture(String path,String xml)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();try(ZipOutputStream z=new ZipOutputStream(b)){z.putNextEntry(new ZipEntry("[Content_Types].xml"));z.write("<Types/>".getBytes("UTF-8"));z.closeEntry();z.putNextEntry(new ZipEntry(path));z.write(xml.getBytes("UTF-8"));z.closeEntry();}return b.toByteArray();}
 @Test public void wordReadsKorean()throws Exception{String h=OfficePreview.render(new ByteArrayInputStream(fixture("word/document.xml","<w:document xmlns:w='urn:w'><w:body><w:p><w:r><w:t>한글 문서 &amp; 표</w:t></w:r></w:p></w:body></w:document>")),".docx");assertTrue(h.contains("한글 문서 &amp; 표"));}
 @Test public void slideReadsPosition()throws Exception{String h=OfficePreview.render(new ByteArrayInputStream(fixture("ppt/slides/slide1.xml","<p:sld xmlns:p='urn:p' xmlns:a='urn:a'><p:spTree><p:sp><p:spPr><a:xfrm><a:off x='10' y='10'/><a:ext cx='1000000' cy='1000000'/></a:xfrm></p:spPr><p:txBody><a:p><a:r><a:t>슬라이드</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:sld>")),".pptx");assertTrue(h.contains("슬라이드"));assertTrue(h.contains("position:absolute"));}
 @Test public void sheetReadsCells()throws Exception{String h=OfficePreview.render(new ByteArrayInputStream(fixture("xl/worksheets/sheet1.xml","<worksheet xmlns='urn:x'><sheetData><row><c r='A1'><v>42</v></c></row></sheetData></worksheet>")),".xlsx");assertTrue(h.contains("<td>42</td>"));}
 @Test public void invalidZipRejected()throws Exception{try{OfficePreview.render(new ByteArrayInputStream(new byte[]{1,2,3}),".docx");fail();}catch(IOException expected){}}
 @Test public void homeWorksDuringRead()throws Exception{Instrumentation i=InstrumentationRegistry.getInstrumentation();Intent intent=new Intent(i.getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);MainActivity a=(MainActivity)i.startActivitySync(intent);File f=new File(a.getCacheDir(),"test.docx");try(FileOutputStream out=new FileOutputStream(f)){out.write(fixture("word/document.xml","<w:document xmlns:w='urn:w'><w:body><w:p><w:r><w:t>sample</w:t></w:r></w:p></w:body></w:document>"));}i.runOnMainSync(()->{a.open(Uri.fromFile(f));a.home();assertFalse(a.inDocument);assertEquals("스마트 문서 뷰어",a.title.getText().toString());});i.waitForIdleSync();i.runOnMainSync(()->a.finish());f.delete();}

 @Test public void actualOpenAndBack()throws Exception{
  Instrumentation i=InstrumentationRegistry.getInstrumentation();
  Intent intent=new Intent(i.getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
  MainActivity a=(MainActivity)i.startActivitySync(intent);
  File f=new File(a.getCacheDir(),"open-test.docx");
  File pdf=new File(a.getCacheDir(),"open-test.pdf");
  try{
   try(FileOutputStream out=new FileOutputStream(f)){out.write(fixture("word/document.xml","<w:document xmlns:w='urn:w'><w:body><w:p><w:r><w:t>테스트 문서</w:t></w:r></w:p></w:body></w:document>"));}
   i.runOnMainSync(()->a.open(Uri.fromFile(f)));
   awaitStatus(i,a,"Office 미리보기");
   i.runOnMainSync(()->{assertNotNull(a.web);assertNotNull(a.activeFile);assertTrue(a.activeFile.length()>0);a.onBackPressed();assertFalse(a.inDocument);assertNull(a.web);});
   PdfDocument doc=new PdfDocument();try(FileOutputStream out=new FileOutputStream(pdf)){PdfDocument.Page p=doc.startPage(new PdfDocument.PageInfo.Builder(300,400,1).create());p.getCanvas().drawText("PDF sample",20,30,new android.graphics.Paint());doc.finishPage(p);doc.writeTo(out);}finally{doc.close();}
   i.runOnMainSync(()->a.open(Uri.fromFile(pdf)));
   awaitStatus(i,a,"1 / 1");
   i.runOnMainSync(()->{assertNotNull(a.pdfView);float original=a.pdfView.scale;a.pdfView.zoomAt(2,a.pdfView.getWidth()/2f,a.pdfView.getHeight()/2f);assertTrue(a.pdfView.scale>original);a.pdfView.reset();assertEquals(original,a.pdfView.scale,.001f);a.onBackPressed();assertFalse(a.inDocument);assertEquals("파일 열기",a.openButton.getText().toString());});
  }finally{i.runOnMainSync(()->a.finish());f.delete();pdf.delete();}
 }
 void awaitStatus(Instrumentation i,MainActivity a,String expected)throws Exception{
  long until=android.os.SystemClock.elapsedRealtime()+20000;
  while(android.os.SystemClock.elapsedRealtime()<until){String[] s={""};i.runOnMainSync(()->s[0]=a.status.getText().toString());if(s[0].startsWith(expected))return;if(s[0].equals("열기 실패"))throw new AssertionError("문서 열기 실패");Thread.sleep(100);}
  throw new AssertionError("Timed out: "+expected);
 }

}
