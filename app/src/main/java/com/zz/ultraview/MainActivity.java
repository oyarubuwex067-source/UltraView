package com.zz.ultraview;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import org.json.JSONObject;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int OPEN=42, EXPORT=43;
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private DeepZoomView viewer;
    private PreviewPane preview;
    private FrameLayout viewport;
    private SharedPreferences savedViews;
    private Button recentButton;
    private ViewerChrome chrome;
    private boolean fullscreen;
    private android.view.GestureDetector exitTap;
    private boolean viewerPresented;
    private final DisplayProbe probe=new DisplayProbe();
    private final Handler viewHandler=new Handler(Looper.getMainLooper());
    private final Runnable captureLoop=new Runnable(){
        @Override public void run(){
            captureView();
            if(!destroyed)viewHandler.postDelayed(this,700);
        }
    };
    private TextView status;
    private DeepZoomCache.Result active;
    private Rect selection;
    private boolean cropping;
    private Button cancelLoad;
    private volatile int generation;
    private volatile boolean destroyed;
    private LanDeepZoom lan;
    private File cache;
    private ExportRequest pending;
    private AtomicBoolean exportCancel;
    private boolean exportRunning;


    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        cache=new File(getFilesDir(),"deepzoom-v2");
        savedViews=getSharedPreferences("deepzoom-view-state",MODE_PRIVATE);
        getWindow().setStatusBarColor(0xff10151d);
        getWindow().setNavigationBarColor(0xff10151d);
        chrome=new ViewerChrome(this,v->pick(),v->moreTools());
        status=chrome.status;
        viewport=chrome.viewport;
        recentButton=chrome.recent;
        recentButton.setOnClickListener(v->reopenLast());
        recentButton.setVisibility(savedViews.contains("last-uri")?View.VISIBLE:View.GONE);
        cancelLoad=chrome.cancel;
        cancelLoad.setOnClickListener(v->cancelLoading());
        chrome.fit.setOnClickListener(v->{if(preview.showing())preview.fit();else viewer.fit();});
        chrome.actual.setOnClickListener(v->{
            if(preview.showing())toast("原像素图块准备完成后可进入 1:1");else viewer.actualSize();
        });
        chrome.rotate.setOnClickListener(v->{
            if(cropping)toggleCrop();
            if(preview.showing())preview.rotate();else viewer.rotate();
        });
        chrome.crop.setOnClickListener(v->toggleCrop());
        chrome.last.setOnClickListener(v->{
            if(cropping)exportSelection();
            else if(viewerPresented||preview.showing())setFullscreen(true);
            else toast("请等待图像显示");
        });
        exitTap=new android.view.GestureDetector(this,new android.view.GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(android.view.MotionEvent e){return true;}
            @Override public boolean onSingleTapConfirmed(android.view.MotionEvent e){
                if(fullscreen&&!destroyed)setFullscreen(false);
                return true;
            }
        });
        exitTap.setIsLongpressEnabled(false);
        installViewer();
        preview=new PreviewPane(this);
        viewport.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        preview.setVisibility(View.GONE);
        setContentView(chrome.root);
        if (getIntent().getData()!=null)load(getIntent().getData());
    }

    private void installViewer(){
        viewer=new DeepZoomView(this,()->{
            if(destroyed)return;
            // A renderer can be killed while the Activity and disk cache stay live.
            // Keep persisted tiles and let the person retry rather than loop forever.
            generation++;active=null;selection=null;cropping=false;viewerPresented=false;preview.clear();
            chrome.cropping(false);cancelLoad.setVisibility(View.GONE);
            stopSharing();
            installViewer();
            showHome();
            status.setText("Android 已停止浏览组件。重新打开原图可复用磁盘图块。");
        });
        viewport.addView(viewer,0,new FrameLayout.LayoutParams(-1,-1));
    }

    private void moreTools(){
        String[] actions={"打开上次图片","导出图片",lan==null?"局域网共享":"管理共享 · 共享中",
                "缓存管理",probe.running()?"结束检测":"性能检测"};
        new AlertDialog.Builder(this).setTitle("更多工具").setItems(actions,(dialog,index)->{
            switch(index){
                case 0: if(savedViews.contains("last-uri"))reopenLast();else toast("暂无上次图片");break;
                case 1: exportSelection();break;
                case 2: share();break;
                case 3: manageCache();break;
                case 4: diagnostics();break;
            }
        }).show();
    }
    private void updateTitle(){
        chrome.title.setText("UltraView"+(lan!=null?" · 共享中":"")+(probe.running()?" · 检测中":""));
    }
    private void setFullscreen(boolean enabled){
        if(fullscreen==enabled)return;
        fullscreen=enabled;
        chrome.focus(enabled);
        getWindow().getDecorView().setSystemUiVisibility(enabled?
                View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:View.SYSTEM_UI_FLAG_VISIBLE);
        if(enabled)Toast.makeText(this,"轻触画面或返回退出全屏",Toast.LENGTH_SHORT).show();
    }
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event){
        // Observe taps without consuming the WebView's pinch, drag or double-tap stream.
        if(fullscreen)exitTap.onTouchEvent(event);
        return super.dispatchTouchEvent(event);
    }
    @Override public void onBackPressed(){
        if(fullscreen)setFullscreen(false);
        else if(cropping)toggleCrop();
        else super.onBackPressed();
    }
    private void showHome(){
        setFullscreen(false);
        chrome.home(true);
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+0.5f);}
    private void pick(){
        if(exportRunning){toast("请先结束当前导出");return;}
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i,OPEN);
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req==EXPORT){ExportRequest p=pending;pending=null;if(result==RESULT_OK&&data!=null&&data.getData()!=null&&p!=null)exportTo(p,data.getData());return;}
        if(req==OPEN&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            Uri uri=data.getData();
            try{getContentResolver().takePersistableUriPermission(uri,data.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(SecurityException ignored){}
            load(uri);
        }
    }

    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        setIntent(intent);
        if(intent.getData()!=null){
            if(exportRunning)toast("请先结束当前导出");
            else load(intent.getData());
        }
    }
    private void cancelLoading(){
        generation++;
        cancelLoad.setVisibility(View.GONE);
        if(!viewerPresented){preview.clear();active=null;viewer.replace(null,0);showHome();}
        status.setText(viewer.showingRegion()?"已取消后台缓存；仍可在当前视图按需浏览":"已取消；已完成的预处理会保留供下次使用");
    }
    private void load(Uri uri){
        if(uri==null || !"content".equals(uri.getScheme()) || android.text.TextUtils.isEmpty(uri.getAuthority())){
            toast("请通过系统文件选择器打开图片");
            return;
        }
        setFullscreen(false);
        chrome.home(false);
        int ticket=++generation;
        long started=SystemClock.elapsedRealtime();
        probe.opened(started);
        preview.clear();
        viewerPresented=false;
        stopSharing();
        active=null;
        cropping=false;selection=null;
        chrome.cropping(false);
        viewer.replace(null,started);
        cancelLoad.setVisibility(View.VISIBLE);
        status.setText("正在读取图像…");
        worker.execute(()->{
            DeepZoomCache.Result result=null;
            String error=null;
            try{
                prepareCacheRoot();
                result=DeepZoomCache.open(getContentResolver(),uri,cache,new DeepZoomCache.Job(){
                    public boolean cancelled(){return generation!=ticket||destroyed;}
                    public boolean region(RegionPyramid region){
                        if(cancelled())return false;
                        runOnUiThread(()->{
                            if(cancelled()){DeepZoomView.release(region);return;}
                            viewer.replaceRegion(region,started,()->{
                                if(cancelled())return;
                                viewerPresented=true;
                                probe.interactive();
                                preview.clear();
                                status.setText(region.width+" × "+region.height+" · TIFF 按需浏览，后台保存完整图块");
                            });
                        });
                        return true;
                    }
                    public void preview(File file,int width,int height){
                        if(cancelled())return;
                        BitmapFactory.Options opt=new BitmapFactory.Options();
                        opt.inJustDecodeBounds=true;
                        BitmapFactory.decodeFile(file.getPath(),opt);
                        if(opt.outWidth<=0||opt.outHeight<=0)return;
                        opt.inSampleSize=1;
                        while(Math.max(opt.outWidth,opt.outHeight)/(long)opt.inSampleSize>1800L)opt.inSampleSize*=2;
                        opt.inJustDecodeBounds=false;
                        Bitmap bitmap=BitmapFactory.decodeFile(file.getPath(),opt);
                        if(bitmap==null)return;
                        runOnUiThread(()->{
                            if(cancelled()||viewerPresented){bitmap.recycle();return;}
                            preview.show(bitmap,width,height,()->{
                                if(!cancelled()&&!viewerPresented){
                                    probe.preview();
                                    Log.i("UltraViewBench","preview_ms="+(SystemClock.elapsedRealtime()-started));
                                }
                            });
                            status.setText("低清预览 · 可拖动、缩放 · 正在准备原分辨率图块");
                        });
                    }
                    public void status(String phase,int pc){
                        if(!cancelled())probe.phase(phase,pc);
                        runOnUiThread(()->{
                            if(generation==ticket&&!destroyed)status.setText((preview.showing()?"低清预览 · ":viewer.showingRegion()?"TIFF 按需浏览 · ":"")+phase+"…"+(pc<0?"":" "+pc+"%"));
                        });
                    }
                });
            }catch(Exception|LinkageError|OutOfMemoryError e){error=message(e);}
            final DeepZoomCache.Result ready=result;
            final String failure=error;
            runOnUiThread(()->{
                if(destroyed||ticket!=generation)return;
                if(ready!=null){
                    if(viewer.showingRegion()){
                        AtomicBoolean once=new AtomicBoolean(false);
                        android.webkit.ValueCallback<String> finishRegion=value->{
                            if(once.compareAndSet(false,true)&&!destroyed&&ticket==generation)
                                presentComplete(ready,uri,ticket,started,("null".equals(value)?null:value));
                        };
                        viewer.eval("window.UltraView?.viewState?.()",finishRegion);
                        viewHandler.postDelayed(()->finishRegion.onReceiveValue(null),220);
                    }else presentComplete(ready,uri,ticket,started,null);
                }else{
                    cancelLoad.setVisibility(View.GONE);
                    if(!preview.showing()&&!viewerPresented)showHome();
                    status.setText((viewer.showingRegion()?"仍可按需浏览；":preview.showing()?"已保留低清预览；":"")+"完整缓存未生成："+failure);
                }
            });
        });
    }
    private void presentComplete(DeepZoomCache.Result ready,Uri uri,int ticket,long started,String regionState){
        active=ready;
        viewerPresented=false;
        probe.cache(ready.reused,ready.resumed);
        rememberUri(uri);
        status.setText(ready.width+" × "+ready.height+" · 正在绘制原分辨率视图");
        Log.i("UltraViewBench","prepared_ms="+(SystemClock.elapsedRealtime()-started)+" cached="+ready.reused);
        String saved=regionState!=null?regionState:savedViews.getString("view-"+ready.dir.getName(),null);
        viewer.replace(ready,started,saved,()->{
            if(destroyed||ticket!=generation||active!=ready)return;
            viewerPresented=true;
            probe.interactive();
            String fromPreview=preview.transferredView();
            if(fromPreview!=null)viewer.restoreView(fromPreview);
            preview.clear();
            cancelLoad.setVisibility(View.GONE);
            status.setText(ready.width+" × "+ready.height+(ready.reused?" · 缓存已复用":ready.resumed?" · 已续用预处理":" · 原图就绪"));
        });
        viewHandler.postDelayed(()->{
            if(!destroyed&&ticket==generation&&active==ready&&!viewerPresented){
                cancelLoad.setVisibility(View.GONE);
                if(!preview.showing())showHome();
                status.setText("完整视图未能显示。可重开原图，保留已生成缓存。");
            }
        },45000);
    }

    private void prepareCacheRoot() throws IOException {
        File old=new File(getCacheDir(),"deepzoom-v2");
        if(!cache.exists()&&old.isDirectory())old.renameTo(cache);
        if(!cache.isDirectory()&&!cache.mkdirs())throw new IOException("无法创建持久图块目录");
    }
    private void rememberUri(Uri uri){
        boolean readable=false;
        for(android.content.UriPermission perm:getContentResolver().getPersistedUriPermissions())
            if(perm.isReadPermission()&&perm.getUri().equals(uri)){readable=true;break;}
        if(readable){
            savedViews.edit().putString("last-uri",uri.toString()).apply();
            recentButton.setVisibility(View.VISIBLE);
        }
    }
    private void reopenLast(){
        if(exportRunning)return;
        String raw=savedViews.getString("last-uri",null);
        if(raw==null){pick();return;}
        load(Uri.parse(raw));
    }
    private void captureView(){
        DeepZoomCache.Result session=active;
        if(session==null||!viewerPresented||destroyed)return;
        viewer.eval("window.UltraView?.viewState?.()",raw->{
            if(session!=active||destroyed||raw==null||raw.length()>512)return;
            try{
                JSONObject v=new JSONObject(raw);
                double x=v.getDouble("x"),y=v.getDouble("y"),z=v.getDouble("zoom");
                int r=v.getInt("rotation");
                if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z)||x<0||y<0||z<=0||
                        (r!=0&&r!=90&&r!=180&&r!=270))return;
                String key="view-"+session.dir.getName();
                String val=new JSONObject().put("x",Math.round(x*16)/16.0).put("y",Math.round(y*16)/16.0)
                        .put("zoom",Math.max(1e-12,Math.round(z*1e8)/1e8)).put("rotation",r).toString();
                if(!val.equals(savedViews.getString(key,null)))savedViews.edit().putString(key,val).apply();
            }catch(Exception ignored){}
        });
    }
    private DeepZoomCache.Job backgroundJob(){
        return new DeepZoomCache.Job(){
            public boolean cancelled(){return destroyed;}
            public void status(String phase,int percent){}
        };
    }
    private static String bytes(long size){
        return size>=1073741824L?String.format(Locale.ROOT,"%.2f GiB",size/1073741824.0):
            String.format(Locale.ROOT,"%.1f MiB",size/1048576.0);
    }
    private boolean cacheBusy(){return exportRunning||cancelLoad.getVisibility()==View.VISIBLE;}
    private void manageCache(){
        if(cacheBusy()){toast("请先结束当前任务");return;}
        worker.execute(()->{
            try{
                prepareCacheRoot();
                List<DeepZoomCache.Entry> list=DeepZoomCache.list(cache,backgroundJob());
                long limit=DeepZoomCache.byteLimit(cache);
                runOnUiThread(()->{if(!destroyed)showCaches(list,limit);});
            }catch(Exception e){runOnUiThread(()->{if(!destroyed)toast("无法读取缓存："+message(e));});}
        });
    }
    private void showCaches(List<DeepZoomCache.Entry> list,long limit){
        ArrayList<String> names=new ArrayList<>();
        long total=0;
        for(DeepZoomCache.Entry v:list){
            total=Long.MAX_VALUE-total<v.bytes?Long.MAX_VALUE:total+v.bytes;
            names.add(v.label+" · "+bytes(v.bytes)+(v.complete?"":" · 待续用"));
        }
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        TextView hdr=new TextView(this);hdr.setPadding(dp(16),dp(12),dp(16),dp(8));
        hdr.setText("总占用 "+bytes(total)+" · 上限 "+(limit==0?"不限":bytes(limit))+"\n仅包含本地预览和图块，不会删除原图。上限约束已完成的图块；生成时还需工作空间。");
        box.addView(hdr);
        ListView rows=new ListView(this);
        rows.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,names));
        box.addView(rows,new LinearLayout.LayoutParams(-1,list.isEmpty()?0:dp(240)));
        AlertDialog d=new AlertDialog.Builder(this).setTitle("持久图块缓存").setView(box)
          .setPositiveButton("完成",null).setNeutralButton("容量上限",(x,y)->quota(limit))
          .setNegativeButton("清除全部",(x,y)->askDelete(null)).create();
        rows.setOnItemClickListener((a,v,i,id)->{d.dismiss();askDelete(list.get(i));});
        d.show();
    }
    private void quota(long old){
        EditText value=dimension((int)Math.min(Integer.MAX_VALUE,old>>20));
        value.setHint("MiB，0 不限");
        AlertDialog d=new AlertDialog.Builder(this).setTitle("缓存上限（MiB；0 不限）").setView(value)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        d.setOnShowListener(e->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                long n=Long.parseLong(value.getText().toString().trim());
                long bytes=Math.multiplyExact(n,1048576L);
                if(n<0)throw new NumberFormatException();
                worker.execute(()->{
                    try{
                        DeepZoomCache.setByteLimit(cache,bytes);
                        runOnUiThread(()->{if(!destroyed)toast("上限已保存；不会自动清除现有图块");});
                    }catch(Exception failed){runOnUiThread(()->{if(!destroyed)toast("无法设置："+message(failed));});}
                });
                d.dismiss();
            }catch(RuntimeException invalid){value.setError("请输入有效的非负整数");}
        }));
        d.show();
    }
    private void askDelete(DeepZoomCache.Entry entry){
        if(cacheBusy())return;
        new AlertDialog.Builder(this).setTitle(entry==null?"清除全部缓存？":"清除所选图片的缓存？")
          .setMessage("原图不会被删除。再次打开时将重新生成被清除的图块。")
          .setNegativeButton("取消",null).setPositiveButton("清除",(d,w)->{
              if(cacheBusy())return;
              if(entry==null||(active!=null&&entry.key.equals(active.dir.getName()))){
                  generation++;viewerPresented=false;
                  stopSharing();active=null;selection=null;cropping=false;chrome.cropping(false);
                  preview.clear();viewer.replace(null,0);showHome();
              }
              worker.execute(()->{
                  try{
                      if(entry==null){
                          DeepZoomCache.clear(cache,backgroundJob());
                          SharedPreferences.Editor edit=savedViews.edit();
                          for(String k:savedViews.getAll().keySet())if(k.startsWith("view-"))edit.remove(k);
                          edit.apply();
                      }else{
                          DeepZoomCache.delete(cache,entry.key,backgroundJob());
                          savedViews.edit().remove("view-"+entry.key).apply();
                      }
                      runOnUiThread(()->{if(!destroyed){if(active==null)status.setText("所选缓存已清除");else toast("所选缓存已清除");}});
                  }catch(Exception e){runOnUiThread(()->{if(!destroyed)toast("清除失败："+message(e));});}
              });
          }).show();
    }
    private void diagnostics(){
        if(!probe.running()){
            probe.start(getWindow());updateTitle();
            toast("检测已开始。现在可打开大图、缩放和拖动，再点“结束检测”。");
            return;
        }
        probe.stop();updateTitle();
        DeepZoomCache.Result current=active;
        android.webkit.ValueCallback<String> finish=js->{
            if(destroyed)return;
            String readout=probe.report(js);
            new AlertDialog.Builder(this).setTitle("性能检测结果").setMessage(readout)
              .setNeutralButton("关闭",null).setPositiveButton("复制报告",(d,w)->{
                  ClipboardManager cb=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                  cb.setPrimaryClip(ClipData.newPlainText("UltraView 性能",readout));
              }).show();
        };
        if(!viewerPresented||current==null){finish.onReceiveValue(null);return;}
        worker.execute(()->{
            try{for(DeepZoomCache.Entry e:DeepZoomCache.list(cache,backgroundJob()))
                if(e.key.equals(current.dir.getName())){probe.disk(e.bytes);break;}}
            catch(Exception ignored){}
            runOnUiThread(()->{
                if(current!=active||!viewerPresented){finish.onReceiveValue(null);return;}
                viewer.eval("window.UltraView?.diagnostics?.()",finish);
            });
        });
    }

    private void toggleCrop(){
        if(active==null||!viewerPresented||exportRunning){toast("请在原图就绪且没有导出任务时裁剪");return;}
        if(cropping){
            viewer.eval("window.UltraView?.cancelCrop()",null);
            cropping=false;selection=null;chrome.cropping(false);
        }else{
            viewer.eval("window.UltraView?.beginCrop()",null);
            cropping=true;chrome.cropping(true);
            toast("拖动裁剪框及四角，再点导出");
        }
    }
    private void exportSelection(){
        if(active==null||!viewerPresented||exportRunning){toast(exportRunning?"正在导出":"请先打开图片并等待原图就绪");return;}
        if(!cropping){askExport();return;}
        DeepZoomCache.Result original=active;
        viewer.eval("window.UltraView?.commitCrop()",value->{
            if(original!=active||destroyed)return;
            try{
                JSONObject box=new JSONObject(value);
                int x=box.getInt("x"),y=box.getInt("y"),w=box.getInt("width"),h=box.getInt("height");
                if(x<0||y<0||w<=0||h<=0||(long)x+w>original.width||(long)y+h>original.height)throw new IllegalArgumentException();
                selection=new Rect(x,y,x+w,y+h);
                cropping=false;chrome.cropping(false);
                askExport();
            }catch(Exception e){cropping=false;chrome.cropping(false);toast("没有有效的裁剪区域");}
        });
    }

    private static String message(Throwable e){return e.getMessage()==null||e.getMessage().isEmpty()?e.getClass().getSimpleName():e.getMessage();}
    private EditText dimension(int v){
        EditText t=new EditText(this);
        t.setInputType(InputType.TYPE_CLASS_NUMBER);t.setText(Integer.toString(v));return t;
    }
    private void askExport(){
        if(active==null){toast("先打开图像");return;}
        if(exportRunning)return;
        final Rect bounds=selection==null||selection.isEmpty()?new Rect(0,0,active.width,active.height):selection;
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(20),dp(8),dp(20),0);
        TextView label=new TextView(this);
        label.setText("原区域："+bounds.width()+" × "+bounds.height()+"。保持原宽高时不缩放，导出 PNG 为 8 位色。");
        box.addView(label);
        EditText w=dimension(bounds.width()),h=dimension(bounds.height());
        w.setContentDescription("导出宽度"); h.setContentDescription("导出高度");
        box.addView(w);box.addView(h);
        AlertDialog d=new AlertDialog.Builder(this).setTitle("导出 PNG：宽 × 高").setView(box)
          .setNegativeButton("取消",null).setNeutralButton("清除裁剪",(x,y)->{selection=null;viewer.eval("window.UltraView?.cancelCrop()",null);})
          .setPositiveButton("选择保存位置",null).create();
        d.setOnShowListener(x->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                int outW=Integer.parseInt(w.getText().toString()),outH=Integer.parseInt(h.getText().toString());
                if(outW<=0||outH<=0)throw new NumberFormatException();
                pending=new ExportRequest(active,bounds,outW,outH);
                Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("image/png");i.putExtra(Intent.EXTRA_TITLE,"UltraView-"+outW+"x"+outH+".png");
                startActivityForResult(i,EXPORT); d.dismiss();
            }catch(NumberFormatException e){toast("请输入有效的正整数宽高");}
        }));d.show();
    }
    private static final class ExportRequest {
        final DeepZoomCache.Result source; final Rect bounds; final int w,h;
        ExportRequest(DeepZoomCache.Result s,Rect r,int w,int h){source=s;bounds=new Rect(r);this.w=w;this.h=h;}
    }
    private void exportTo(ExportRequest p,Uri uri){
        if(p.source!=active||exportRunning){toast("源图已变化，请重新导出");return;}
        exportRunning=true;
        AtomicBoolean cancel=new AtomicBoolean();
        exportCancel=cancel;
        AlertDialog d=new AlertDialog.Builder(this).setTitle("正在导出 PNG").setMessage("0%")
            .setCancelable(false).setNegativeButton("取消",null).create();
        d.setOnShowListener(x->d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{
            cancel.set(true);d.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            d.setMessage("正在结束导出…");
        }));
        d.show();
        worker.execute(()->{
            String error=null; int[] last={-1};
            try(OutputStream out=getContentResolver().openOutputStream(uri,"w");
                ImageSource source=new DziImageSource(p.source.dir,p.source.width,p.source.height)){
                if(out==null)throw new IOException("无法打开保存位置");
                ImageExporter.writePng(source,p.bounds.left,p.bounds.top,p.bounds.width(),p.bounds.height(),p.w,p.h,out,(done,total)->{
                    int pct=(int)(100L*done/total);
                    if(pct!=last[0]){last[0]=pct;runOnUiThread(()->{if(!destroyed&&!cancel.get())d.setMessage(pct+"%");});}
                    return !cancel.get()&&!destroyed;
                });
            }catch(Exception|OutOfMemoryError e){
                error=message(e);
                try{android.provider.DocumentsContract.deleteDocument(getContentResolver(),uri);}
                catch(Exception ignored){error+="；保存位置可能留有不完整文件";}
            }
            final String failure=error;
            runOnUiThread(()->{
                exportRunning=false;exportCancel=null;
                if(!destroyed){d.dismiss();toast(failure==null?"已导出 PNG":"未完成导出："+failure);}
            });
        });
    }

    private void share(){
        if(lan!=null){
            showShare();return;
        }
        if(active==null||!viewerPresented){toast("待完整图块准备好后可分享");return;}
        try{
            ArrayList<InetAddress> ips=new ArrayList<>();ArrayList<String> labels=new ArrayList<>();
            for(NetworkInterface nic:Collections.list(NetworkInterface.getNetworkInterfaces())){
                if(!nic.isUp()||nic.isLoopback())continue;
                String n=nic.getName();
                if(!(n.startsWith("wlan")||n.startsWith("ap")||n.startsWith("softap")||n.startsWith("swlan")||n.startsWith("wifi")))continue;
                for(InetAddress addr:Collections.list(nic.getInetAddresses()))
                    if(addr instanceof Inet4Address&&(addr.isSiteLocalAddress()||addr.isLinkLocalAddress())){
                        ips.add(addr);labels.add(addr.getHostAddress()+" ("+n+")");
                    }
            }
            if(ips.isEmpty()){toast("未找到 Wi-Fi 或热点的局域网地址");return;}
            final DeepZoomCache.Result shared=active;
            new AlertDialog.Builder(this).setTitle("共享当前图像到局域网")
                .setItems(labels.toArray(new String[0]),(d,i)->{
                    if(active!=shared||lan!=null)return;
                    try {lan=LanDeepZoom.start(ips.get(i),getAssets(),shared.dir);updateTitle();showShare();}
                    catch(Exception e){toast("无法启动："+message(e));}
                }).setNegativeButton("取消",null).show();
        }catch(Exception e){toast("无法读取局域网地址："+message(e));}
    }
    private void showShare(){
        if(lan==null)return;
        String url=lan.url();
        new AlertDialog.Builder(this).setTitle("同一 Wi-Fi 或热点内打开")
            .setMessage(url+"\n\n这是未加密的本地链接，只在可信网络使用。链接持有者可浏览当前图像；切到后台可能继续共享。用完请点「停止共享」。")
            .setPositiveButton("复制链接",(d,w)->{
                ClipboardManager cb=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                cb.setPrimaryClip(ClipData.newPlainText("UltraView",url));
            }).setNegativeButton("停止共享",(d,w)->stopSharing()).setNeutralButton("关闭",null).show();
    }
    private void stopSharing(){if(lan!=null){try{lan.close();}catch(Exception ignored){}lan=null;}if(chrome!=null&&!destroyed)updateTitle();}
    @Override public void onTrimMemory(int level){super.onTrimMemory(level);if(viewer!=null&&level>=10)viewer.trimCache(level);}
    @Override protected void onResume(){
        super.onResume();
        viewHandler.removeCallbacks(captureLoop);
        viewHandler.post(captureLoop);
    }
    @Override protected void onPause(){
        viewHandler.removeCallbacks(captureLoop);
        captureView();
        super.onPause();
    }
    @Override protected void onDestroy(){
        destroyed=true;
        viewHandler.removeCallbacksAndMessages(null);
        probe.close();
        if(preview!=null)preview.clear();
        generation++;
        if(exportCancel!=null)exportCancel.set(true);
        stopSharing();
        active=null;
        if(viewer!=null)viewer.close();
        super.onDestroy();
    }
}
