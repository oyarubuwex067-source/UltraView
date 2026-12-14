package com.zz.ultraview;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.IOException;

/** JPEG/PNG: index in background once, then read only the requested disk region. */
final class ScanlineSource implements ImageSource {
    static { System.loadLibrary("ultraview"); }

    /**
     * Invoked on the calling background thread. Return false to cancel;
     * totals cover scanline and interlace passes and may change by phase.
     */
    interface Progress {
        boolean onProgress(long completed, long total);
    }

    private long handle;
    private final int width, height;

    private ScanlineSource(long[] result) {
        handle = result[0];
        width = (int)result[1];
        height = (int)result[2];
    }

    static ScanlineSource open(ParcelFileDescriptor fd, File cacheRoot) throws IOException {
        return open(fd, cacheRoot, null);
    }

    static ScanlineSource open(ParcelFileDescriptor fd, File cacheRoot, Progress progress) throws IOException {
        try (ParcelFileDescriptor owned = fd) {
            if (!cacheRoot.isDirectory() && !cacheRoot.mkdirs() && !cacheRoot.isDirectory()) {
                throw new IOException("无法创建图块缓存目录");
            }
            long[] result = nativeOpen(owned.getFd(), cacheRoot.getAbsolutePath(), progress);
            if (result == null) throw new IOException("JPEG/PNG 解码失败");
            return new ScanlineSource(result);
        }
    }

    @Override public int width() { return width; }
    @Override public int height() { return height; }

    @Override public synchronized Bitmap read(int x, int y, int w, int h, int sample) throws IOException {
        if (handle == 0) throw new IOException("图像已关闭");
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || sample <= 0 ||
                (long)x + w > width || (long)y + h > height) {
            throw new IOException("无效的读取区域");
        }
        int outWidth = (int)(((long)w + sample - 1) / sample);
        int outHeight = (int)(((long)h + sample - 1) / sample);
        Bitmap bitmap = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888);
        String error = nativeRead(handle, x, y, w, h, sample, bitmap);
        if (error != null) {
            bitmap.recycle();
            throw new IOException(error);
        }
        return bitmap;
    }

    @Override public synchronized void close() {
        if (handle != 0) { nativeClose(handle); handle = 0; }
    }

    private static native long[] nativeOpen(int fd, String cacheDir, Progress progress) throws IOException;
    private static native String nativeRead(long handle, int x, int y, int w, int h, int sample, Bitmap bitmap);
    private static native void nativeClose(long handle);
}
