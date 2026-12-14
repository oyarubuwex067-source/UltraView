package com.zz.ultraview;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;

/** The full-resolution RGBA8 layer of an on-disk Deep Zoom image (256px, 1px overlap). */
final class DziImageSource implements ImageSource {
    private static final int TILE = 256, OVERLAP = 1, CACHE_TILES = 8, MAX_READ_EDGE = 512;

    private final File level;
    private final int width, height;
    private final LinkedHashMap<Long, Tile> cache = new LinkedHashMap<>(12, .75f, true);
    private boolean closed;

    DziImageSource(File sessionDir, int width, int height) throws IOException {
        if (sessionDir == null || width < 1 || height < 1) throw new IOException("Deep Zoom 图像尺寸无效");
        this.width = width;
        this.height = height;
        int maxLevel = Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(width, height) - 1);
        File root = sessionDir.getCanonicalFile();
        File expected = new File(new File(root, "image_files"), Integer.toString(maxLevel));
        File canonical = expected.getCanonicalFile();
        if (!canonical.equals(expected) || !canonical.isDirectory()) {
            throw new IOException("找不到 Deep Zoom 原始分辨率图层：" + maxLevel);
        }
        this.level = canonical;
    }

    @Override public int width() { return width; }
    @Override public int height() { return height; }

    /**
     * Reads a bounded output tile, using center-of-sample nearest pixels when sample > 1.
     * The size restriction is only on this decoder call, not on the source or total export.
     */
    @Override public synchronized Bitmap read(int x, int y, int w, int h, int sample) throws IOException {
        if (closed) throw new IOException("Deep Zoom 图像已关闭");
        if (x < 0 || y < 0 || w < 1 || h < 1 || sample < 1 ||
                x + (long)w > width || y + (long)h > height) {
            throw new IOException("Deep Zoom 请求区域超出图像范围");
        }
        int outW = (int)((w + (long)sample - 1) / sample);
        int outH = (int)((h + (long)sample - 1) / sample);
        if (outW > MAX_READ_EDGE || outH > MAX_READ_EDGE) {
            throw new IOException("请分块读取 Deep Zoom 图像，单次最多 512 × 512 输出像素");
        }
        Bitmap output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        boolean success = false;
        try {
            int[] row = new int[outW];
            for (int oy = 0; oy < outH; oy++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Deep Zoom 读取已取消");
                int sy = y + (int)Math.min(h - 1L, oy * (long)sample + sample / 2);
                int ty = sy / TILE;
                int ox = 0;
                while (ox < outW) {
                    int sx = x + (int)Math.min(w - 1L, ox * (long)sample + sample / 2);
                    int tx = sx / TILE;
                    Tile t = tile(tx, ty);
                    int endOfCore = (int)Math.min(width, (tx + 1L) * TILE);
                    int nr = (int)Math.min(outW - ox, (endOfCore - (long)sx + sample - 1) / sample);
                    int idx = (sy - t.top) * t.width + sx - t.left;
                    if (sample == 1) {
                        System.arraycopy(t.argb, idx, row, ox, nr);
                    } else {
                        for (int k = 0; k < nr; k++) {
                            int px = x + (int)Math.min(w - 1L, (ox + (long)k) * sample + sample / 2);
                            row[ox + k] = t.argb[(sy - t.top) * t.width + px - t.left];
                        }
                    }
                    ox += nr;
                }
                output.setPixels(row, 0, outW, 0, oy, outW, 1);
            }
            success = true;
            return output;
        } finally {
            if (!success) output.recycle();
        }
    }

    private Tile tile(int tx, int ty) throws IOException {
        long key = ((long)ty << 32) | (tx & 0xffffffffL);
        Tile cached = cache.get(key);
        if (cached != null) return cached;
        String name = tx + "_" + ty + ".png";
        File tileFile = new File(level, name);
        if (!tileFile.equals(tileFile.getCanonicalFile()) || !tileFile.isFile()) {
            throw new IOException("Deep Zoom 缺少原始分辨率 PNG 图块：" + name);
        }

        int left = Math.max(0, tx * TILE - OVERLAP);
        int top = Math.max(0, ty * TILE - OVERLAP);
        int right = (int)Math.min(width, (tx + 1L) * TILE + OVERLAP);
        int bottom = (int)Math.min(height, (ty + 1L) * TILE + OVERLAP);
        int tileW = right - left, tileH = bottom - top;

        // Reject malformed/mismatched cache tiles before allocating a decoded bitmap.
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(tileFile.getPath(), bounds);
        if (bounds.outWidth != tileW || bounds.outHeight != tileH || !"image/png".equals(bounds.outMimeType)) {
            throw new IOException("Deep Zoom PNG 图块尺寸或格式不正确：" + name);
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inScaled = false;
        Bitmap decoded;
        try { decoded = BitmapFactory.decodeFile(tileFile.getPath(), options); }
        catch (RuntimeException e) { throw new IOException("无法解码 Deep Zoom PNG 图块：" + name, e); }
        if (decoded == null) throw new IOException("无法解码 Deep Zoom PNG 图块：" + name);
        try {
            if (decoded.getWidth() != tileW || decoded.getHeight() != tileH) {
                throw new IOException("Deep Zoom PNG 解码尺寸不正确：" + name);
            }
            if (cache.size() >= CACHE_TILES) cache.remove(cache.keySet().iterator().next());
            int[] argb = new int[tileW * tileH];
            decoded.getPixels(argb, 0, tileW, 0, 0, tileW, tileH);
            Tile loaded = new Tile(left, top, tileW, argb);
            cache.put(key, loaded);
            return loaded;
        } finally {
            decoded.recycle();
        }
    }

    @Override public synchronized void close() {
        closed = true;
        cache.clear(); // The session owns the immutable on-disk tile files.
    }

    private static final class Tile {
        final int left, top, width;
        final int[] argb;

        Tile(int left, int top, int width, int[] argb) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.argb = argb;
        }
    }
}
