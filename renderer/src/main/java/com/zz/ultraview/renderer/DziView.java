package com.zz.ultraview.renderer;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.*;
import java.io.*;
import java.util.Collections;
import java.util.regex.Pattern;

/** Read-only synthetic HTTPS origin. The WebView never receives a file URL or JNI bridge. */
public class DziView extends WebView {
    private static final String HOST="appassets.androidplatform.net";
    private static final String PREFIX="/assets/deepzoom/";
    private static final Pattern ASSET=Pattern.compile("[A-Za-z0-9_./@-]+");
    private static final class Source {
        final DziSource data;
        final String route="/dzi/"+java.util.UUID.randomUUID()+"/";
        Source(DziSource data){this.data=data;}
    }
    private volatile Source source;
    private volatile String page;
    private long opened;
    private boolean closed;
    private Runnable whenReady;
    public DziView(Context ctx,Runnable rendererGone){
        super(ctx);
        setBackgroundColor(0xff0b0d11);
        WebSettings s=getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                return !request.isForMainFrame()||!request.getUrl().toString().equals(page);
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                Uri uri=request.getUrl();
                if(!"GET".equals(request.getMethod())||!"https".equals(uri.getScheme())||
                   !HOST.equals(uri.getHost())||uri.getPort()!=-1)return missing();
                String path=uri.getEncodedPath();
                if(path==null)return missing();
                try{
                    if(path.startsWith(PREFIX)){
                        String name=path.substring(PREFIX.length());
                        if(!ASSET.matcher(name).matches()||name.contains("..")||name.startsWith("/"))return missing();
                        return response(name,getContext().getAssets().open("deepzoom/"+name));
                    }
                    Source current=source;
                    if(current!=null&&path.startsWith(current.route)){
                        String name=path.substring(current.route.length());
                        InputStream stream=current.data.open(name,
                            () -> current!=source || Thread.currentThread().isInterrupted());
                        if(stream!=null)return response(name,stream);
                    }
                }catch(IOException|NumberFormatException ignored){}
                return missing();
            }
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
                if(!closed){close();rendererGone.run();}
                return true; // This WebView is not reusable; stop the renderer crash here.
            }
            @Override public void onPageFinished(WebView view,String url){
                if(url.equals(page))checkFirstTile(url,0);
            }
        });
    }
    private void checkFirstTile(String url,int poll){
        if(closed||!url.equals(page)||poll>240)return;
        eval("typeof window.UltraView==='object'&&window.UltraView.status().firstTile===true",result->{
            if(closed||!url.equals(page))return;
            if("true".equals(result)){
                postVisualStateCallback(1,new VisualStateCallback(){
                    @Override public void onComplete(long id){
                        if(closed||!url.equals(page))return;
                        Log.i("UltraViewBench","viewer_ready_ms="+(SystemClock.elapsedRealtime()-opened));
                        Runnable notify=whenReady;whenReady=null;
                        if(notify!=null)notify.run();
                    }
                });
            }else postDelayed(()->checkFirstTile(url,poll+1),poll<12?28:180);
        });
    }
    public final void show(DziSource data) {
        present(data,SystemClock.elapsedRealtime(),null,null);
    }
    protected final DziSource currentSource(){Source s=source;return s==null?null:s.data;}
    protected final void present(DziSource data,long openingStarted,String restoreState,Runnable ready){
        if(closed)throw new IllegalStateException("DziView closed");
        Source next=data==null?null:new Source(data);
        stopLoading();page=null;
        Source previous=source;
        source=next;
        if(previous!=null&&previous.data!=data)previous.data.onDetach();
        whenReady=ready;
        if(next==null){loadUrl("about:blank");return;}
        opened=openingStarted;
        setInitialScale(0);
        // Apply the saved view before the first tile selection, not after first paint.
        String view=validatedView(restoreState);
        page="https://"+HOST+PREFIX+"index.html?dzi="+Uri.encode(next.route+"image.dzi")+
          (next.data.minimumLevel()<0?"":"&minlevel="+next.data.minimumLevel())+
          (view==null?"":"&view="+Uri.encode(view));
        loadUrl(page);
    }
    protected void eval(String script, ValueCallback<String> result){if(!closed&&source!=null)evaluateJavascript(script,result);}
    public final void fit(){eval("window.UltraView?.fit()",null);}
    public final void actualSize(){eval("window.UltraView?.actualSize()",null);}
    public final void rotate(){eval("window.UltraView?.rotate?.(90)",null);}
    public final void restoreView(String raw){
        String view=validatedView(raw);
        if(view!=null)eval("window.UltraView?.restoreViewState?.("+view+")",null);
    }
    private static String validatedView(String raw){
        if(raw==null||raw.length()>512)return null;
        try{
            org.json.JSONObject p=new org.json.JSONObject(raw);
            double x=p.getDouble("x"),y=p.getDouble("y"),z=p.getDouble("zoom");
            int rot=p.getInt("rotation");
            if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z)||x<0||y<0||z<=0||
                    (rot!=0&&rot!=90&&rot!=180&&rot!=270))return null;
            org.json.JSONObject canonical=new org.json.JSONObject().put("x",x).put("y",y).put("zoom",z).put("rotation",rot);
            return canonical.toString();
        }catch(org.json.JSONException invalid){return null;}
    }
    public final void trimCache(int level){if(level==10||level==15||level>=60)eval("window.UltraView?.trimCache?.()",null);}
    public final void close(){
        if(closed)return;
        closed=true;
        Source previous=source;
        source=null;
        if(previous!=null)previous.data.onDetach();
        page=null;
        whenReady=null;
        stopLoading();
        if(getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)getParent()).removeView(this);
        destroy();
    }
    private static WebResourceResponse response(String name,InputStream stream){
        String mime=name.endsWith(".html")?"text/html":name.endsWith(".js")?"application/javascript":
            name.endsWith(".css")?"text/css":name.endsWith(".png")?"image/png":
            name.endsWith(".svg")?"image/svg+xml":name.endsWith(".dzi")?"application/xml":"application/octet-stream";
        String encoding=mime.startsWith("text/")||mime.equals("application/javascript")||mime.equals("application/xml")?"UTF-8":null;
        return new WebResourceResponse(mime,encoding,200,"OK",Collections.singletonMap("X-Content-Type-Options","nosniff"),stream);
    }
    private static WebResourceResponse missing(){
        return new WebResourceResponse("text/plain","UTF-8",404,"Not found",Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
    }
}
