package com.zz.ultraview;

import android.content.res.AssetManager;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Read-only ephemeral sharing of one already-generated private Deep Zoom directory. */
final class LanDeepZoom implements Closeable {
    private static final int MAX_HEADERS = 8192;
    private static final int SOCKET_DEADLINE_MS = 8000;
    private static final int MAX_DZI_BYTES = 64 * 1024;
    private static final int MAX_ASSET_BYTES = 2 * 1024 * 1024;
    // Limit an individual encoded tile, never the dimensions or size of the source image.
    private static final long MAX_TILE_BYTES = 8L * 1024 * 1024;
    private static final Pattern TILE_PATH = Pattern.compile(
            "image_files/[0-9]{1,2}/[0-9]{1,10}_[0-9]{1,10}\\.(?:png|jpe?g)");
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final File root;
    private final byte[] manifest;
    private final Map<String, Resource> resources;
    private final ServerSocket listener;
    private final String host;
    private final String prefix;
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor network = new ThreadPoolExecutor(
            4, 4, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16),
            (run) -> daemon(run, "UltraView Deep Zoom HTTP"));
    private final ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(
            1, (run) -> daemon(run, "UltraView Deep Zoom deadline"));

    static LanDeepZoom start(InetAddress bindAddress, AssetManager assets,
                             File generationDir) throws IOException {
        checkAddress(bindAddress);
        if (assets == null || generationDir == null)
            throw new IOException("尚无可分享的 Deep Zoom 图像");
        return new LanDeepZoom(bindAddress, assets, generationDir);
    }

    private static void checkAddress(InetAddress bindAddress) throws IOException {
        if (!(bindAddress instanceof Inet4Address)
                || !(bindAddress.isSiteLocalAddress() || bindAddress.isLinkLocalAddress())
                || bindAddress.isAnyLocalAddress() || bindAddress.isLoopbackAddress()) {
            throw new IOException("需要 Wi-Fi 或热点的本地 IPv4 地址");
        }
    }

    private LanDeepZoom(InetAddress bindAddress, AssetManager assets,
                        File generationDir) throws IOException {
        root = generationDir.getCanonicalFile();
        File dzi = acceptedFile(root, "image.dzi");
        if (dzi == null) throw new IOException("Deep Zoom 图像已不可用");
        try (FileInputStream in = new FileInputStream(dzi)) {
            manifest = readBounded(in, MAX_DZI_BYTES);
        }
        resources = loadResources(assets);
        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        prefix = "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret) + "/";
        listener = new ServerSocket();
        watchdog.setRemoveOnCancelPolicy(true);
        try {
            listener.bind(new InetSocketAddress(bindAddress, 0), 8);
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
        host = bindAddress.getHostAddress() + ":" + listener.getLocalPort();
        daemon(this::accept, "UltraView Deep Zoom accept").start();
    }

    String url() { return "http://" + host + prefix + "index.html?dzi=" + prefix + "image.dzi&controls=1"; }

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
                    ScheduledFuture<?> deadline = watchdog.schedule(() -> closeClient(client),
                            SOCKET_DEADLINE_MS, TimeUnit.MILLISECONDS);
                    try {
                        network.execute(() -> {
                            try { serve(client); } finally { deadline.cancel(false); }
                        });
                    } catch (RejectedExecutionException busy) {
                        deadline.cancel(false);
                        closeClient(client);
                    }
                } catch (RejectedExecutionException stopping) {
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
    }

    private void serve(Socket client) {
        try {
            client.setSoTimeout(3500);
            InputStream in = new BufferedInputStream(client.getInputStream(), 2048);
            OutputStream out = new BufferedOutputStream(client.getOutputStream(), 8192);
            int[] remaining = {MAX_HEADERS};
            String[] first = readLine(in, remaining).split(" ", -1);
            if (first.length != 3 || !first[2].equals("HTTP/1.1") || first[1].length() > 260) {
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
                serveRoute(route, out);
            }
        } catch (IOException | RejectedExecutionException ignored) {
            // EOF, disconnects and deadlines do not retain viewer state.
        } finally {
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


    private void serveRoute(String requestTarget, OutputStream out) throws IOException {
        int query = requestTarget.indexOf('?');
        String route = query < 0 ? requestTarget : requestTarget.substring(0, query);
        if (route.isEmpty()) {
            respond(out, "302 Found", "text/plain; charset=utf-8", EMPTY,
                    "Location: " + prefix + "index.html?dzi=" + prefix
                            + "image.dzi&controls=1\r\n");
            return;
        }
        Resource r = resources.get(route);
        if (r != null) {
            respond(out, "200 OK", r.type, r.bytes);
            return;
        }
        if (route.equals("image.dzi")) {
            respond(out, "200 OK", "application/xml; charset=utf-8", manifest);
            return;
        }
        File tile = acceptedFile(root, route);
        if (tile == null) {
            respond(out, "404 Not Found", "text/plain; charset=utf-8", EMPTY);
            return;
        }
        try (FileInputStream in = new FileInputStream(tile)) {
            long size = in.getChannel().size();
            if (size <= 0 || size > MAX_TILE_BYTES) {
                respond(out, "422 Unprocessable Content", "text/plain; charset=utf-8", EMPTY);
                return;
            }
            writeHeaders(out, "200 OK", route.endsWith(".png") ? "image/png" : "image/jpeg",
                    size, "");
            byte[] buffer = new byte[16384];
            for (long remaining = size; remaining > 0; ) {
                if (stopped.get()) throw new IOException("Share stopped");
                int n = in.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (n < 0) throw new EOFException();
                out.write(buffer, 0, n);
                remaining -= n;
            }
            out.flush();
        }
    }

    private static File acceptedFile(File canonicalRoot, String route) throws IOException {
        if (!route.equals("image.dzi") && !TILE_PATH.matcher(route).matches()) return null;
        File file = new File(canonicalRoot, route);
        // No symlinks in a generated pyramid, even a symlink pointing elsewhere under root.
        return file.equals(file.getCanonicalFile()) && file.isFile() ? file : null;
    }

    private static final class Resource {
        final String type;
        final byte[] bytes;
        Resource(String type, byte[] bytes) { this.type = type; this.bytes = bytes; }
    }

    private static Map<String, Resource> loadResources(AssetManager assets) throws IOException {
        String[][] routes = {
                {"index.html", "text/html; charset=utf-8"},
                {"viewer.js", "application/javascript; charset=utf-8"},
                {"viewer.css", "text/css; charset=utf-8"},
                {"vendor/openseadragon-6.1.1.min.js", "application/javascript; charset=utf-8"},
                {"vendor/LICENSE-OpenSeadragon.txt", "text/plain; charset=utf-8"},
        };
        Map<String, Resource> loaded = new HashMap<>();
        for (String[] route : routes) {
            try (InputStream in = assets.open("deepzoom/" + route[0])) {
                loaded.put(route[0], new Resource(route[1], readBounded(in, MAX_ASSET_BYTES)));
            }
        }
        return loaded;
    }

    private static byte[] readBounded(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() > max - n) throw new IOException("共享清单或资源尺寸异常");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static final byte[] EMPTY = new byte[0];

    private static void respond(OutputStream out, String status, String type, byte[] data)
            throws IOException {
        respond(out, status, type, data, "");
    }

    private static void respond(OutputStream out, String status, String type, byte[] data,
                                String extra) throws IOException {
        writeHeaders(out, status, type, data.length, extra);
        out.write(data);
        out.flush();
    }

    private static void writeHeaders(OutputStream out, String status, String type, long size,
                                     String extra) throws IOException {
        String headers = "HTTP/1.1 " + status + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + size + "\r\n"
                + "Connection: close\r\nCache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Cross-Origin-Resource-Policy: same-origin\r\nReferrer-Policy: no-referrer\r\n"
                + "Content-Security-Policy: default-src 'none'; connect-src 'self'; img-src 'self' data: blob:;"
                + " style-src 'self' 'unsafe-inline'; script-src 'self'; frame-ancestors 'none';"
                + " base-uri 'none'; form-action 'none'; object-src 'none'\r\n" + extra + "\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
    }
}
