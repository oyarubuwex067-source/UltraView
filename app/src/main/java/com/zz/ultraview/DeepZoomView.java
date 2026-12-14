package com.zz.ultraview;

import android.content.Context;
import android.webkit.ValueCallback;
import com.zz.ultraview.renderer.DziSource;
import com.zz.ultraview.renderer.DziView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Adapts the app's persistent cache and native TIFF decoder to the renderer. */
final class DeepZoomView extends DziView {
    private static final ExecutorService REGION_CLOSE=Executors.newSingleThreadExecutor(task->{
        Thread t=new Thread(task,"UltraView tile source cleanup");t.setDaemon(true);return t;
    });
    static void release(RegionPyramid region){if(region!=null)REGION_CLOSE.execute(region::close);}

    private static final class RegionSource extends DziSource {
        private final RegionPyramid region;
        RegionSource(RegionPyramid region){this.region=region;}
        @Override protected int minimumLevel(){return region.minLevel;}
        @Override protected InputStream descriptor(){
            return new ByteArrayInputStream(region.manifest().getBytes(StandardCharsets.UTF_8));
        }
        @Override protected InputStream tile(int level,int x,int y,BooleanSupplier cancelled){
            byte[] data=region.tile(level,x,y,new VipsBridge.Token(){
                @Override public boolean isCancelled(){return cancelled.getAsBoolean();}
                @Override public void progress(int percent){}
            });
            return data==null?null:new ByteArrayInputStream(data);
        }
        @Override protected void onDetach(){release(region);}
    }

    DeepZoomView(Context context,Runnable rendererGone){super(context,rendererGone);}
    void replace(DeepZoomCache.Result next,long started){replace(next,started,null,null);}
    void replace(DeepZoomCache.Result next,long started,String restore,Runnable ready){
        present(next==null?null:DziSource.directory(next.dir),started,restore,ready);
    }
    void replaceRegion(RegionPyramid region,long started,Runnable ready){
        present(new RegionSource(region),started,null,ready);
    }
    boolean showingRegion(){return currentSource() instanceof RegionSource;}
    @Override protected void eval(String script,ValueCallback<String> result){super.eval(script,result);}
}
