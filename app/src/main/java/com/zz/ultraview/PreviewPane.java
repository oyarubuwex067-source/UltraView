package com.zz.ultraview;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import org.json.JSONObject;

/** Temporary overview. The original pixel coordinates are carried into the tiled viewer. */
final class PreviewPane extends View {
    private Bitmap bitmap;
    private int originalW,originalH,rotation;
    private float magnification=1,dx,dy;
    private boolean adjusted;
    private Runnable firstDraw;
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector scale;
    private final GestureDetector pan;

    PreviewPane(Context c){
        super(c);
        setBackgroundColor(0xff0b0d11);
        setContentDescription("低分辨率预览，完整图块仍在后台准备");
        scale=new ScaleGestureDetector(c,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                zoom(d.getScaleFactor(),d.getFocusX(),d.getFocusY());
                return true;
            }
        });
        scale.setQuickScaleEnabled(false);
        pan=new GestureDetector(c,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onScroll(MotionEvent a,MotionEvent b,float x,float y){
                if(!scale.isInProgress()&&bitmap!=null){dx-=x;dy-=y;adjusted=true;constrain();invalidate();}
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e){zoom(2,e.getX(),e.getY());return true;}
        });
    }
    void show(Bitmap b,int w,int h,Runnable drawn){
        bitmap=b;originalW=w;originalH=h;firstDraw=drawn;
        magnification=1;dx=dy=0;rotation=0;adjusted=false;
        setVisibility(VISIBLE);invalidate();
    }
    void clear(){
        bitmap=null;firstDraw=null;
        setVisibility(GONE);
    }
    boolean showing(){return bitmap!=null&&getVisibility()==VISIBLE;}
    void fit(){if(!showing())return;dx=dy=0;magnification=1;adjusted=true;invalidate();}
    void rotate(){
        if(!showing())return;
        rotation=(rotation+90)%360;
        dx=dy=0;adjusted=true;constrain();invalidate();
    }
    private float fitScale(){
        if(bitmap==null||getWidth()==0||getHeight()==0)return 1;
        boolean swapped=rotation==90||rotation==270;
        return Math.min((float)getWidth()/(swapped?bitmap.getHeight():bitmap.getWidth()),
                        (float)getHeight()/(swapped?bitmap.getWidth():bitmap.getHeight()));
    }
    private void zoom(float amount,float centerX,float centerY){
        if(!showing()||!Float.isFinite(amount)||amount<=0)return;
        float next=Math.max(1,Math.min(5,magnification*amount));
        float factor=next/magnification;
        dx=(dx+getWidth()*.5f-centerX)*factor+centerX-getWidth()*.5f;
        dy=(dy+getHeight()*.5f-centerY)*factor+centerY-getHeight()*.5f;
        magnification=next;adjusted=true;constrain();invalidate();
    }
    private void constrain(){
        if(bitmap==null)return;
        float s=fitScale()*magnification;
        boolean swapped=rotation==90||rotation==270;
        float x=Math.max(0,((swapped?bitmap.getHeight():bitmap.getWidth())*s-getWidth())*.5f);
        float y=Math.max(0,((swapped?bitmap.getWidth():bitmap.getHeight())*s-getHeight())*.5f);
        dx=Math.max(-x,Math.min(x,dx));dy=Math.max(-y,Math.min(y,dy));
    }
    private Matrix transform(){
        Matrix m=new Matrix();
        m.postTranslate(-bitmap.getWidth()*.5f,-bitmap.getHeight()*.5f);
        m.postRotate(rotation);
        float s=fitScale()*magnification;
        m.postScale(s,s);
        m.postTranslate(getWidth()*.5f+dx,getHeight()*.5f+dy);
        return m;
    }
    String transferredView(){
        if(!showing()||!adjusted||originalW<=0||originalH<=0)return null;
        try{
            Matrix invert=new Matrix();
            if(!transform().invert(invert))return null;
            float[] xy={getWidth()*.5f,getHeight()*.5f};
            invert.mapPoints(xy);
            return new JSONObject().put("x",Math.max(0,Math.min(originalW,xy[0]/bitmap.getWidth()*originalW)))
                    .put("y",Math.max(0,Math.min(originalH,xy[1]/bitmap.getHeight()*originalH)))
                    .put("zoom",(double)(fitScale()*magnification*bitmap.getWidth()/originalW))
                    .put("rotation",rotation).toString();
        }catch(Exception ignored){return null;}
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        if(bitmap!=null){
            c.drawBitmap(bitmap,transform(),paint);
            Runnable check=firstDraw;firstDraw=null;
            if(check!=null)post(check);
        }
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        if(bitmap==null)return false;
        scale.onTouchEvent(e);pan.onTouchEvent(e);
        if(e.getActionMasked()==MotionEvent.ACTION_UP)performClick();
        return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
}
