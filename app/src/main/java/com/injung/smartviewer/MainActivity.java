package com.injung.smartviewer;
import android.app.Activity;
import android.os.*;
import android.content.*;
import android.net.Uri;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.graphics.drawable.GradientDrawable;
import android.provider.OpenableColumns;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
 final int BG=0xff101827, CARD=0xff202c40, WHITE=0xfff8fafc, MUTED=0xffb6c4d8;
 LinearLayout root, controls; Button openButton; PdfZoomView pdfView; FrameLayout body; TextView title, status;
 final ExecutorService worker=Executors.newFixedThreadPool(2);
 Future<?> task; int generation=0, page=0, count=0; float zoom=1;
 boolean inDocument=false; File activeFile; WebView web;
 @Override public void onCreate(Bundle saved){super.onCreate(saved);getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
 root=new LinearLayout(this);root.setOrientation(1);root.setPadding(dp(16),dp(12),dp(16),dp(12));root.setBackgroundColor(BG);setContentView(root);
 LinearLayout nav=new LinearLayout(this);nav.setGravity(Gravity.CENTER_VERTICAL);
 Button home=button("홈",v->home());nav.addView(home);title=label("스마트 문서 뷰어",20,WHITE);title.setMaxLines(2);nav.addView(title,new LinearLayout.LayoutParams(0,-2,1));root.addView(nav);
 openButton=button("파일 열기",v->pick());openButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff2563eb));root.addView(openButton,new LinearLayout.LayoutParams(-1,dp(56)));
 controls=new LinearLayout(this);root.addView(controls);status=label("",13,MUTED);root.addView(status);
 body=new FrameLayout(this);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));home();
 if(Intent.ACTION_VIEW.equals(getIntent().getAction())&&getIntent().getData()!=null)open(getIntent().getData());
 }
 int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
 TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setPadding(dp(6),dp(6),dp(6),dp(6));return t;}
 Button button(String s,View.OnClickListener l){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextColor(WHITE);b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(CARD));b.setOnClickListener(l);return b;}
 void pick(){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(i,1);}
 @Override protected void onActivityResult(int r,int c,Intent d){super.onActivityResult(r,c,d);if(r==1&&c==RESULT_OK&&d!=null&&d.getData()!=null){Uri u=d.getData();try{getContentResolver().takePersistableUriPermission(u,d.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}open(u);}}
 void clearBody(){body.removeAllViews();if(pdfView!=null){pdfView.release();pdfView=null;}if(web!=null){web.stopLoading();web.destroy();web=null;}}
 void cancel(){generation++;if(task!=null)task.cancel(true);task=null;clearBody();if(activeFile!=null){activeFile.delete();activeFile=null;}controls.removeAllViews();}
 void home(){cancel();inDocument=false;title.setText("스마트 문서 뷰어");status.setText("내 휴대폰에서 안전하게 · 오프라인");ScrollView sc=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(1);TextView info=label("PDF · PPTX · DOCX · XLSX · TXT",15,MUTED);info.setGravity(Gravity.CENTER);list.addView(info);list.addView(label("파일 종류를 선택할 필요 없이 위 파일 열기에서 모든 지원 문서를 열 수 있습니다.",14,MUTED));list.addView(label("최근 문서",17,WHITE));String recent=getPreferences(0).getString("recent",""),uri=getPreferences(0).getString("uri","");if(!recent.isEmpty()&&!uri.isEmpty()){Button b=button(recent,v->open(Uri.parse(uri)));list.addView(b);}else list.addView(label("아직 열린 문서가 없습니다.",14,MUTED));list.addView(label("구형 DOC · PPT · XLS는 미지원",12,MUTED));sc.addView(list);body.addView(sc);}
 @Override public void onBackPressed(){if(inDocument){home();}else super.onBackPressed();}
 void message(String s){clearBody();ScrollView sc=new ScrollView(this);TextView t=label(s,16,WHITE);t.setTextIsSelectable(true);sc.addView(t);body.addView(sc);}
 void loading(){clearBody();ProgressBar p=new ProgressBar(this);FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.CENTER);body.addView(p,lp);status.setText("문서 읽는 중 · 홈 버튼으로 취소 가능");}
 String filename(Uri u){String name=u.getLastPathSegment();try(android.database.Cursor q=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(q!=null&&q.moveToFirst())name=q.getString(0);}catch(Exception ignored){}return name==null?"문서":name;}
 InputStream stream(Uri u)throws IOException{InputStream in=getContentResolver().openInputStream(u);if(in==null)throw new IOException("파일을 읽을 수 없습니다.");return in;}
 String type(Uri u,String name)throws IOException{String n=name.toLowerCase(Locale.ROOT);for(String ext:new String[]{".pdf",".pptx",".docx",".xlsx",".txt",".doc",".ppt",".xls"})if(n.endsWith(ext))return ext;String m=getContentResolver().getType(u);if(m!=null){if(m.equals("application/pdf"))return ".pdf";if(m.contains("presentationml"))return ".pptx";if(m.contains("wordprocessingml"))return ".docx";if(m.contains("spreadsheetml"))return ".xlsx";if(m.equals("text/plain"))return ".txt";}try(InputStream in=stream(u)){byte[] b=new byte[5];int k=in.read(b);if(k==5&&new String(b,java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"))return ".pdf";}throw new IOException("지원하는 파일 형식이 아닙니다.");}
 void copy(InputStream in,OutputStream out,long limit)throws IOException{byte[] b=new byte[16384];long total=0;int n;while((n=in.read(b))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();total+=n;if(total>limit)throw new IOException("파일이 너무 큽니다.");out.write(b,0,n);}}
 void open(Uri uri){cancel();inDocument=true;title.setText("문서");loading();int token=generation;task=worker.submit(()->{File file=null;try{String name=filename(uri),ext=type(uri,name);String text=null;if(ext.equals(".pdf")){file=File.createTempFile("pdf-",".pdf",getCacheDir());try(InputStream in=stream(uri);OutputStream out=new FileOutputStream(file)){copy(in,out,128L*1024*1024);}int pages;try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)){try(PdfRenderer p=new PdfRenderer(fd)){pages=p.getPageCount();}}if(pages<1)throw new IOException("빈 PDF 파일입니다.");File ready=file;file=null;runOnUiThread(()->{if(token!=generation||isFinishing()){ready.delete();return;}activeFile=ready;remember(uri,name);count=pages;page=0;zoom=1;pdfControls();renderPage();});return;}if(ext.equals(".txt")){try(InputStream in=stream(uri);ByteArrayOutputStream out=new ByteArrayOutputStream()){copy(in,out,4000000);text=out.toString("UTF-8");}}else if(ext.equals(".doc")||ext.equals(".ppt")||ext.equals(".xls"))throw new IOException("구형 Office 형식은 아직 지원하지 않습니다. DOCX, PPTX, XLSX 또는 PDF가 필요합니다.");else{String html;try(InputStream in=stream(uri)){html=OfficePreview.render(in,ext);}file=File.createTempFile("office-",".html",getCacheDir());try(Writer w=new OutputStreamWriter(new FileOutputStream(file),java.nio.charset.StandardCharsets.UTF_8)){w.write(html);}}
 final String result=text;final File ready=file;file=null;runOnUiThread(()->{if(token!=generation||isFinishing()){if(ready!=null)ready.delete();return;}remember(uri,name);if(ready==null){status.setText("텍스트");message(result);}else{activeFile=ready;status.setText("Office 미리보기 · 일부 서식은 다를 수 있습니다");showOffice(ready);}});}catch(Exception|OutOfMemoryError e){fail(token,e);}finally{if(file!=null)file.delete();}});}
 void remember(Uri u,String name){title.setText(name);getPreferences(0).edit().putString("recent",name).putString("uri",u.toString()).apply();}
 void fail(int token,Throwable e){runOnUiThread(()->{if(token!=generation||isFinishing())return;status.setText("열기 실패");message("문서를 열 수 없습니다.\n"+(e.getMessage()==null?e.getClass().getSimpleName():e.getMessage())+"\n\n홈 또는 파일 열기 버튼을 이용하세요.");});}
 void showOffice(File f){clearBody();web=new WebView(this);WebSettings s=web.getSettings();s.setJavaScriptEnabled(false);s.setAllowFileAccess(true);s.setAllowContentAccess(false);s.setAllowFileAccessFromFileURLs(false);s.setAllowUniversalAccessFromFileURLs(false);s.setBlockNetworkLoads(true);s.setSupportZoom(true);s.setUseWideViewPort(true);s.setLoadWithOverviewMode(true);s.setBuiltInZoomControls(true);s.setDisplayZoomControls(false);web.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){return true;}@Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){if(req.isForMainFrame())status.setText("미리보기 오류: "+err.getDescription());}@Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){if(web==v){body.removeView(v);v.destroy();web=null;status.setText("미리보기 중단");message("문서 표시가 중단되었습니다. 홈으로 돌아갈 수 있습니다.");}return true;}});body.addView(web);web.loadUrl(Uri.fromFile(f).toString());}
 void pdfControls(){controls.removeAllViews();for(String s:new String[]{"이전","다음","−","＋","맞춤"}){Button b=button(s,v->{if(s.equals("이전")){if(page>0){page--;renderPage();}}else if(s.equals("다음")){if(page+1<count){page++;renderPage();}}else if(pdfView!=null){if(s.equals("맞춤"))pdfView.reset();else pdfView.zoomAt(s.equals("＋")?1.3f:1f/1.3f,pdfView.getWidth()/2f,pdfView.getHeight()/2f);}});controls.addView(b,new LinearLayout.LayoutParams(0,-2,1));}}
 void renderPage(){if(activeFile==null)return;if(task!=null)task.cancel(true);int token=++generation;File f=activeFile;int index=page;int width=Math.max(1200,Math.min(2400,getResources().getDisplayMetrics().widthPixels*2));loading();task=worker.submit(()->{try{Bitmap b;try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);PdfRenderer p=new PdfRenderer(fd);PdfRenderer.Page pg=p.openPage(index)){double scale=Math.min((double)width/pg.getWidth(),4000.0/pg.getHeight());int w=Math.max(1,(int)(pg.getWidth()*scale)),h=Math.max(1,(int)(pg.getHeight()*scale));b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);b.eraseColor(Color.WHITE);pg.render(b,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);}runOnUiThread(()->{if(token!=generation||isFinishing()){b.recycle();return;}clearBody();status.setText((index+1)+" / "+count+" · 두 손가락 확대");pdfView=new PdfZoomView(this,b);body.addView(pdfView,new FrameLayout.LayoutParams(-1,-1));});}catch(Exception|OutOfMemoryError e){fail(token,e);}});}
 @Override protected void onDestroy(){cancel();worker.shutdownNow();super.onDestroy();}
}