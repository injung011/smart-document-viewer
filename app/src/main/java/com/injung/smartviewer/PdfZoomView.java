package com.injung.smartviewer;
import android.content.Context;
import android.graphics.*;
import android.view.*;
final class PdfZoomView extends View {
 Bitmap bitmap; final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
 final ScaleGestureDetector scaleDetector; final GestureDetector gestureDetector;
 float scale=1,fit=1,x=0,y=0,lastX,lastY; boolean dragging;
 PdfZoomView(Context context,Bitmap image){super(context);bitmap=image;setContentDescription("PDF 페이지: 두 손가락으로 확대 또는 축소");setBackgroundColor(0xff202c40);
 scaleDetector=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){@Override public boolean onScale(ScaleGestureDetector d){zoomAt(d.getScaleFactor(),d.getFocusX(),d.getFocusY());return true;}});
 gestureDetector=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener(){@Override public boolean onDown(MotionEvent e){return true;}@Override public boolean onDoubleTap(MotionEvent e){if(scale>fit*1.1f)reset();else zoomAt(2f,e.getX(),e.getY());return true;}});}
 @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);reset();}
 void reset(){if(bitmap==null||getWidth()==0||getHeight()==0)return;fit=Math.min((float)getWidth()/bitmap.getWidth(),(float)getHeight()/bitmap.getHeight());scale=fit;x=(getWidth()-bitmap.getWidth()*scale)/2;y=(getHeight()-bitmap.getHeight()*scale)/2;invalidate();}
 void zoomAt(float factor,float fx,float fy){if(bitmap==null||fit<=0||!Float.isFinite(factor)||factor<=0)return;float next=Math.max(fit,Math.min(fit*6,scale*factor));float ratio=next/scale;x=fx-(fx-x)*ratio;y=fy-(fy-y)*ratio;scale=next;clamp();invalidate();}
 void clamp(){if(bitmap==null)return;float w=bitmap.getWidth()*scale,h=bitmap.getHeight()*scale;x=w<=getWidth()?(getWidth()-w)/2:Math.min(0,Math.max(getWidth()-w,x));y=h<=getHeight()?(getHeight()-h)/2:Math.min(0,Math.max(getHeight()-h,y));}
 @Override protected void onDraw(Canvas c){super.onDraw(c);if(bitmap!=null&&!bitmap.isRecycled())c.drawBitmap(bitmap,null,new RectF(x,y,x+bitmap.getWidth()*scale,y+bitmap.getHeight()*scale),paint);}
 @Override public boolean onTouchEvent(MotionEvent e){scaleDetector.onTouchEvent(e);gestureDetector.onTouchEvent(e);switch(e.getActionMasked()){case MotionEvent.ACTION_DOWN:dragging=true;lastX=e.getX();lastY=e.getY();break;case MotionEvent.ACTION_POINTER_DOWN:dragging=false;break;case MotionEvent.ACTION_MOVE:if(e.getPointerCount()==1&&!scaleDetector.isInProgress()){if(dragging){x+=e.getX()-lastX;y+=e.getY()-lastY;clamp();invalidate();}lastX=e.getX();lastY=e.getY();dragging=true;}break;case MotionEvent.ACTION_POINTER_UP:dragging=false;break;case MotionEvent.ACTION_UP:case MotionEvent.ACTION_CANCEL:dragging=false;break;}return true;}
 void release(){if(bitmap!=null){bitmap.recycle();bitmap=null;}}
}
