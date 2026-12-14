package com.zz.ultraview;

import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.FrameMetrics;
import android.view.Window;
import android.webkit.WebView;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.Locale;

/** Explicit local diagnostic session. FrameMetrics is an Activity window metric, not GPU timing. */
final class DisplayProbe implements AutoCloseable {
    private HandlerThread thread;
    private Window.OnFrameMetricsAvailableListener listener;
    private Window window;
    private String appVersion="";
    private final int[] histogram = new int[501];
    private int frames, droppedCallbacks, peakPssKiB;
    private long windowStarted, sourceStart, previewAt, interactiveAt;
    private boolean cacheHit, resumed;
    private String phases = "";
    private long diskBytes = -1L;

    synchronized void opened(long started) {
        sourceStart=started;previewAt=0;interactiveAt=0;diskBytes=-1;
        cacheHit=false;resumed=false;phases="";
    }
    synchronized void preview() {if(sourceStart>0&&previewAt==0)previewAt=SystemClock.elapsedRealtime();}
    synchronized void interactive() {if(sourceStart>0&&interactiveAt==0)interactiveAt=SystemClock.elapsedRealtime();}
    synchronized void cache(boolean hit,boolean resume) {cacheHit=hit;resumed=resume;}
    synchronized void disk(long value) {diskBytes=value;}
    synchronized void phase(String label,int pc) {
        if(sourceStart==0||(pc>=0&&pc!=100&&pc!=0))return;
        if(phases.length()<360)phases+=String.format(Locale.ROOT,"\n  %s%s：%d ms",label,pc>=0?" "+pc+"%":"",SystemClock.elapsedRealtime()-sourceStart);
    }
    private synchronized void pss() {
        try{
            Debug.MemoryInfo info=new Debug.MemoryInfo();
            Debug.getMemoryInfo(info);
            peakPssKiB=Math.max(peakPssKiB,info.getTotalPss());
        }catch(RuntimeException ignored){}
    }
    synchronized boolean running(){return listener!=null;}
    synchronized void start(Window target) {
        if(listener!=null)return;
        Arrays.fill(histogram,0);frames=0;droppedCallbacks=0;peakPssKiB=0;
        android.content.Context context=target.getContext();
        try{
            appVersion=context.getPackageManager().getPackageInfo(context.getPackageName(),0).versionName;
        }catch(android.content.pm.PackageManager.NameNotFoundException missing){appVersion="";}
        windowStarted=SystemClock.elapsedRealtime();window=target;
        HandlerThread monitor=new HandlerThread("UltraView diagnostic");
        monitor.start();thread=monitor;
        Handler handler=new Handler(monitor.getLooper());
        listener=(w,m,d)->{
            synchronized(DisplayProbe.this){
                if(thread!=monitor)return;
                long dt=m.getMetric(FrameMetrics.TOTAL_DURATION);
                if(dt>=0){
                    histogram[(int)Math.min(500,(dt+999_999L)/1_000_000L)]++;
                    frames++;
                }
                droppedCallbacks+=d;
            }
        };
        target.addOnFrameMetricsAvailableListener(listener,handler);
        handler.post(new Runnable(){ public void run(){
            synchronized(DisplayProbe.this){if(thread!=monitor)return;}
            pss();
            handler.postDelayed(this,500);
        }});
    }
    synchronized void stop() {
        if(listener==null)return;
        window.removeOnFrameMetricsAvailableListener(listener);
        listener=null;window=null;
        HandlerThread t=thread;thread=null;
        if(t!=null)t.quitSafely();
    }
    private String q(double p) {
        if(frames<=0)return "未测";
        int target=(int)Math.ceil(frames*p), total=0;
        for(int i=0;i<histogram.length;i++){
            total+=histogram[i];
            if(total>=target)return i==500?"≥500 ms":i+" ms";
        }
        return "未测";
    }
    private String since(long t) {return sourceStart>0&&t>=sourceStart?(t-sourceStart)+" ms":"未测";}
    synchronized String report(String json) {
        android.content.pm.PackageInfo web=WebView.getCurrentWebViewPackage();
        String viewer=web==null?"未知":web.versionName;
        String extra="未取到已就绪的浏览器指标";
        try{if(json!=null){JSONObject o=new JSONObject(json);extra=o.toString(2);}}catch(Exception ignored){}
        return "UltraView "+appVersion+" · 本机诊断\n"+Build.MANUFACTURER+" "+Build.MODEL+
              " · Android "+Build.VERSION.RELEASE+" · WebView "+viewer+
              "\n来源：实际运行此 app 的设备；若在模拟器中运行，需按模拟器数据解读。"+
              "\n首个低清预览： "+since(previewAt)+
              "\n视图首块且可交互： "+since(interactiveAt)+
              (cacheHit?"（命中持久层）":"")+(resumed?"（续用已检查的阶段）":"")+
              "\n图块磁盘： "+(diskBytes<0?"未测":diskBytes+" 字节")+
              "\nAndroid 窗口帧： "+frames+"，P50 "+q(.50)+" / P95 "+q(.95)+" / P99 "+q(.99)+
              "，未送达回调 "+droppedCallbacks+
              "\n应用主进程峰值采样 PSS： "+(peakPssKiB>0?peakPssKiB+" KiB":"未测")+
              "\n窗口帧仅统计采样期间已上报的帧；PSS 每 500 ms 采样，不含独立 WebView 渲染进程。"+
              "\n处理阶段："+phases+"\nWebView："+extra;
    }
    @Override public void close(){stop();}
}
