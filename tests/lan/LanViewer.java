package com.zz.ultraview;

import android.graphics.Bitmap;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Ephemeral, read-only tile sharing. Callers must stop it before closing the source. */
final class LanViewer implements Closeable {
    private static final int TILE = 384;
    private static final int MAX_SAMPLE = 1 << 23;
    private static final int MAX_HEADERS = 8192;
    private static final int SOCKET_DEADLINE_MS = 8000;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final Semaphore decodeSlot = new Semaphore(1);
    private final ExecutorService decoder;
    private final ImageSource source;
    private final int width;
    private final int height;
    private final ServerSocket listener;
    private final String host;
    private final String prefix;
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor network = new ThreadPoolExecutor(
            2, 2, 0, TimeUnit.MILLISECONDS, new SynchronousQueue<>(),
            (run) -> daemon(run, "UltraView LAN HTTP"));
    private final ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(
            1, (run) -> daemon(run, "UltraView LAN deadline"));

    static LanViewer start(InetAddress bindAddress, ImageSource source,
                           ExecutorService decodeExecutor) throws IOException {
        if (!(bindAddress instanceof Inet4Address)
                || !(bindAddress.isSiteLocalAddress() || bindAddress.isLinkLocalAddress())
                || bindAddress.isAnyLocalAddress() || bindAddress.isLoopbackAddress()) {
            throw new IOException("需要 Wi-Fi 或热点的本地 IPv4 地址");
        }
        if (source == null || decodeExecutor == null || decodeExecutor.isShutdown()
                || source.width() <= 0 || source.height() <= 0) {
            throw new IOException("没有可分享的图像");
        }
        return new LanViewer(bindAddress, source, decodeExecutor);
    }

    private LanViewer(InetAddress bindAddress, ImageSource source,
                      ExecutorService decodeExecutor) throws IOException {
        this.source = source;
        this.decoder = decodeExecutor;
        this.width = source.width();
        this.height = source.height();
        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        prefix = "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret) + "/";
        listener = new ServerSocket();
        try {
            listener.bind(new InetSocketAddress(bindAddress, 0), 4);
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
        watchdog.setRemoveOnCancelPolicy(true);
        host = bindAddress.getHostAddress() + ":" + listener.getLocalPort();
        daemon(this::accept, "UltraView LAN accept").start();
    }

    String url() { return "http://" + host + prefix; }

    private static Thread daemon(Runnable run, String name) {
        Thread thread = new Thread(run, name);
        thread.setDaemon(true);
        return thread;
    }

    private void accept() {
        while (!stopped.get()) {
            try {
                Socket client = listener.accept();
                clients.add(client);
                if (stopped.get()) {
                    closeClient(client);
                    return;
                }
                try {
                    network.execute(() -> serve(client));
                } catch (RejectedExecutionException busy) {
                    // Do not create another connection thread or an unbounded work queue.
                    closeClient(client);
                }
            } catch (IOException e) {
                if (!stopped.get()) close();
                return;
            }
        }
    }

    private void closeClient(Socket client) {
        try { client.close(); } catch (IOException ignored) { }
        clients.remove(client);
    }

    @Override public void close() {
        if (!stopped.compareAndSet(false, true)) return;
        try { listener.close(); } catch (IOException ignored) { }
        for (Socket client : clients) closeClient(client);
        network.shutdownNow();
        watchdog.shutdownNow();
        // The owner controls the decoder's lifetime. Any queued LAN job will check stopped.
    }

    private void serve(Socket client) {
        ScheduledFuture<?> deadline = null;
        try {
            client.setSoTimeout(3500);
            deadline = watchdog.schedule(() -> closeClient(client), SOCKET_DEADLINE_MS,
                    TimeUnit.MILLISECONDS);
            InputStream in = new BufferedInputStream(client.getInputStream(), 2048);
            OutputStream out = new BufferedOutputStream(client.getOutputStream(), 8192);
            int[] remaining = {MAX_HEADERS};
            String[] first = readLine(in, remaining).split(" ", -1);
            if (first.length != 3 || !first[2].equals("HTTP/1.1") || first[1].length() > 160) {
                respond(out, "400 Bad Request", "text/plain", EMPTY);
                return;
            }
            String requestHost = null;
            boolean body = false;
            for (;;) {
                String line = readLine(in, remaining);
                if (line.isEmpty()) break;
                int colon = line.indexOf(':');
                if (colon < 1 || Character.isWhitespace(line.charAt(0))) {
                    respond(out, "400 Bad Request", "text/plain", EMPTY);
                    return;
                }
                String key = line.substring(0, colon).toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if (key.equals("host")) {
                    if (requestHost != null) {
                        respond(out, "400 Bad Request", "text/plain", EMPTY);
                        return;
                    }
                    requestHost = value;
                } else if (key.equals("transfer-encoding")
                        || (key.equals("content-length") && !value.equals("0"))) {
                    body = true;
                }
            }
            if (body || !host.equals(requestHost)) {
                respond(out, "400 Bad Request", "text/plain", EMPTY);
            } else if (!first[0].equals("GET")) {
                respond(out, "405 Method Not Allowed", "text/plain", EMPTY);
            } else if (!first[1].startsWith(prefix)) {
                respond(out, "404 Not Found", "text/plain", EMPTY);
            } else {
                String route = first[1].substring(prefix.length());
                if (route.isEmpty()) {
                    respond(out, "200 OK", "text/html; charset=utf-8", PAGE);
                } else if (route.equals("info")) {
                    byte[] data = ("{\"width\":" + width + ",\"height\":" + height
                            + ",\"tile\":" + TILE + "}").getBytes(StandardCharsets.UTF_8);
                    respond(out, "200 OK", "application/json; charset=utf-8", data);
                } else {
                    sendTile(route, out);
                }
            }
        } catch (IOException | RejectedExecutionException ignored) {
            // EOF, timeouts and oversized requests close the connection without retaining state.
        } finally {
            if (deadline != null) deadline.cancel(false);
            closeClient(client);
        }
    }

    private static String readLine(InputStream in, int[] remaining) throws IOException {
        StringBuilder line = new StringBuilder();
        while (remaining[0]-- > 0) {
            int next = in.read();
            if (next == -1) throw new EOFException();
            if (next == '\r') {
                if (remaining[0]-- <= 0 || in.read() != '\n') throw new IOException("Invalid header");
                return line.toString();
            }
            if ((next < 32 && next != '\t') || next > 126) throw new IOException("Invalid header");
            line.append((char) next);
        }
        throw new IOException("Request too large");
    }

    private void sendTile(String route, OutputStream out) throws IOException {
        String[] fields = route.split("/", -1);
        if (fields.length != 4 || !fields[0].equals("tile")) {
            respond(out, "404 Not Found", "text/plain", EMPTY);
            return;
        }
        int sample = number(fields[1]), x = number(fields[2]), y = number(fields[3]);
        long span = ((long) TILE) * sample;
        if (sample < 1 || sample > MAX_SAMPLE || (sample & (sample - 1)) != 0
                || x < 0 || y < 0 || x >= width || y >= height || x % span != 0 || y % span != 0) {
            respond(out, "400 Bad Request", "text/plain", EMPTY);
            return;
        }
        if (stopped.get() || !decodeSlot.tryAcquire()) {
            respond(out, "503 Service Unavailable", "text/plain", EMPTY);
            return;
        }
        int tileWidth = (int) Math.min(span, width - (long) x);
        int tileHeight = (int) Math.min(span, height - (long) y);
        Future<byte[]> result;
        try {
            result = decoder.submit(() -> {
                Bitmap bitmap = null;
                try {
                    if (stopped.get()) throw new IOException("Share stopped");
                    bitmap = source.read(x, y, tileWidth, tileHeight, sample);
                    if (bitmap == null || bitmap.getWidth() > TILE || bitmap.getHeight() > TILE) {
                        throw new IOException("Unexpected tile size");
                    }
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream(16384);
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) {
                        throw new IOException("Tile compression failed");
                    }
                    return bytes.toByteArray();
                } finally {
                    if (bitmap != null) bitmap.recycle();
                    decodeSlot.release();
                }
            });
        } catch (RejectedExecutionException e) {
            decodeSlot.release();
            respond(out, "503 Service Unavailable", "text/plain", EMPTY);
            return;
        }
        try {
            respond(out, "200 OK", "image/png", result.get(5000, TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            respond(out, "503 Service Unavailable", "text/plain", EMPTY);
        } catch (ExecutionException e) {
            respond(out, "422 Unprocessable Content", "text/plain", EMPTY);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int number(String value) {
        if (!value.matches("[0-9]{1,10}")) return -1;
        try { return Integer.parseInt(value); } catch (NumberFormatException e) { return -1; }
    }

    private static final byte[] EMPTY = new byte[0];

    private static void respond(OutputStream out, String status, String type, byte[] data)
            throws IOException {
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + type + "\r\nContent-Length: " + data.length + "\r\n"
                + "Connection: close\r\nCache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Cross-Origin-Resource-Policy: same-origin\r\nReferrer-Policy: no-referrer\r\n"
                + "Cross-Origin-Opener-Policy: same-origin\r\n"
                + "Content-Security-Policy: default-src 'none'; connect-src 'self'; img-src 'self';"
                + " style-src 'unsafe-inline'; script-src 'sha256-" + SCRIPT_HASH
                + "'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static final String SCRIPT = """
            'use strict';
            const c=document.querySelector('canvas'), ctx=c.getContext('2d'), label=document.querySelector('output');
            let W,H,T,s=1,min=1,cx=0,cy=0,sample=1,busy=false,desired=[],running=false,epoch=0,blockedUntil=0;
            const imgCache=new Map(), failures=new Set(), points=new Map();
            const vw=()=>c.clientWidth, vh=()=>c.clientHeight;
            const fit=()=>{if(!W)return; min=Math.min(vw()/W,vh()/H); s=min;cx=W/2;cy=H/2;redraw()};
            function clamp(){
              let h=vw()/s/2,v=vh()/s/2;
              cx=2*h>=W?W/2:Math.min(W-h,Math.max(h,cx));
              cy=2*v>=H?H/2:Math.min(H-v,Math.max(v,cy));
            }
            function zoom(f,x,y){
              if(!W)return;
              const a=cx+(x-vw()/2)/s,b=cy+(y-vh()/2)/s;
              s=Math.min(Math.max(8,min),Math.max(min,s*f));
              cx=a-(x-vw()/2)/s;cy=b-(y-vh()/2)/s;clamp();redraw();
            }
            function redraw(){
              if(running)return;running=true;requestAnimationFrame(draw);
            }
            function draw(){
              running=false;if(!W)return;
              const dpr=Math.min(2,window.devicePixelRatio||1),sw=vw(),sh=vh();
              if(!sw||!sh)return;
              if(c.width!==Math.round(sw*dpr)||c.height!==Math.round(sh*dpr)){
                c.width=Math.round(sw*dpr);c.height=Math.round(sh*dpr);
              }
              ctx.setTransform(dpr,0,0,dpr,0,0);ctx.clearRect(0,0,sw,sh);
              ctx.imageSmoothingEnabled=s<1;
              const previous=sample;sample=1;
              while(sample<8388608&&sample*s<0.55)sample*=2;
              if(previous!==sample){epoch++;failures.clear();}
              const span=T*sample,l=Math.max(0,cx-sw/s/2),t=Math.max(0,cy-sh/s/2);
              const r=Math.min(W,cx+sw/s/2),b=Math.min(H,cy+sh/s/2);
              function tileRect(x,y,z){
                return [(x-cx)*s+sw/2,(y-cy)*s+sh/2,Math.min(z,W-x)*s,Math.min(z,H-y)*s];
              }
              const lower=[...imgCache.entries()].filter(([,v])=>v.sample>sample)
                .sort((a,b)=>b[1].sample-a[1].sample);
              for(const [,v] of lower){
                if(v.x>=r||v.y>=b||v.x+v.sample*T<=l||v.y+v.sample*T<=t)continue;
                ctx.drawImage(v.image,...tileRect(v.x,v.y,T*v.sample));
              }
              desired=[];
              for(let y=Math.floor(t/span)*span;y<b;y+=span){
                for(let x=Math.floor(l/span)*span;x<r;x+=span){
                  const key=sample+'/'+x+'/'+y, v=imgCache.get(key);
                  if(v){
                    ctx.drawImage(v.image,...tileRect(x,y,span));
                    imgCache.delete(key);imgCache.set(key,v);
                  } else if(!failures.has(key)) desired.push({key,x,y,sample});
                }
              }
              desired.sort((a,b)=>Math.hypot(a.x+span/2-cx,a.y+span/2-cy)-Math.hypot(b.x+span/2-cx,b.y+span/2-cy));
              label.textContent=W.toLocaleString()+' × '+H.toLocaleString()+' | '+(100*s).toFixed(2)+'%'+(failures.size?' | 部分图块无法解码':'');
              if(Date.now()>=blockedUntil)load();
            }
            async function load(){
              if(busy||!desired.length)return;
              busy=true;
              const task=desired[0], e=epoch;

              try{
                const response=await fetch('./tile/'+task.key,{cache:'no-store',credentials:'omit'});
                if(response.status===503)throw new Error('busy');
                if(!response.ok){
                  if(e===epoch){
                    failures.add(task.key);
                    if(failures.size>256)failures.delete(failures.values().next().value);
                  }
                } else {
                  const image=await createImageBitmap(await response.blob());
                  imgCache.set(task.key,{...task,image});
                  while(imgCache.size>72){
                    const key=imgCache.keys().next().value;
                    imgCache.get(key).image.close();imgCache.delete(key);
                  }
                }
              }catch(error){
                blockedUntil=Date.now()+900;
                setTimeout(redraw,920);
              }finally{
                busy=false;redraw();
              }
            }
            function coords(e){let b=c.getBoundingClientRect();return {x:e.clientX-b.left,y:e.clientY-b.top};}
            function pair(){
              let [a,b]=points.values();
              return [Math.hypot(a.x-b.x,a.y-b.y), (a.x+b.x)/2,(a.y+b.y)/2];
            }
            c.addEventListener('pointerdown',e=>{
              if(points.size>=2)return;
              points.set(e.pointerId,coords(e));c.setPointerCapture(e.pointerId);
            });
            c.addEventListener('pointermove',e=>{
              if(!W||!points.has(e.pointerId))return;
              const o=points.get(e.pointerId),n=coords(e);
              if(points.size===2){
                const [before,x,y]=pair();points.set(e.pointerId,n);
                const [after,j,k]=pair();
                cx+=(x-j)/s;cy+=(y-k)/s;
                if(before>1&&after>1)zoom(after/before,j,k);
                else {clamp();redraw();}
              }else{
                points.set(e.pointerId,n);
                cx+=(o.x-n.x)/s;cy+=(o.y-n.y)/s;clamp();redraw();
              }
            });
            for(const ev of ['pointerup','pointercancel','lostpointercapture'])
              c.addEventListener(ev,e=>points.delete(e.pointerId));
            c.addEventListener('wheel',e=>{
              e.preventDefault();const p=coords(e);zoom(Math.exp(-Math.max(-240,Math.min(240,e.deltaY))*0.003),p.x,p.y);
            },{passive:false});
            c.addEventListener('dblclick',e=>{const p=coords(e);zoom(2,p.x,p.y)});
            document.querySelector('#fit').onclick=fit;
            document.querySelector('#one').onclick=()=>{if(W)zoom(1/s,vw()/2,vh()/2)};
            window.addEventListener('resize',()=>{if(!W)return;min=Math.min(vw()/W,vh()/H);s=Math.max(s,min);clamp();redraw()});
            fetch('./info',{cache:'no-store',credentials:'omit'}).then(r=>{
              if(!r.ok)throw new Error('unavailable');return r.json();
            }).then(m=>{W=m.width;H=m.height;T=m.tile;fit()}).catch(()=>{label.textContent='图像共享已结束或无法连接'});
            """;
    private static final String SCRIPT_HASH = scriptHash();
    private static final byte[] PAGE = ("""
            <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>UltraView 局域网预览</title><style>
            *{box-sizing:border-box}html,body{margin:0;width:100%;height:100%;background:#101216;color:#eee}
            body{display:flex;flex-direction:column;font:16px system-ui,sans-serif}
            header{display:flex;gap:8px;align-items:center;padding:8px}
            button{border:1px solid #777;border-radius:5px;background:#262a30;color:#eee;padding:6px 10px}
            output{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
            canvas{width:100%;flex:1;min-height:0;display:block;touch-action:none;cursor:grab}
            </style></head><body>
            <header><button id="fit">适应</button><button id="one">1:1</button><output>正在连接…</output></header>
            <canvas aria-label="共享图像"></canvas><script>""" + SCRIPT + "</script></body></html>")
            .getBytes(StandardCharsets.UTF_8);

    private static String scriptHash() {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(SCRIPT.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
