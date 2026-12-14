package com.zz.ultraview;

/** All JNI calls run on the image worker, never on the UI thread. */
final class VipsBridge {
    static { System.loadLibrary("ultraview_vips"); }
    interface Token {
        boolean isCancelled();
        void progress(int percent);
    }
    static native long nativeDimensions(String inputPath);
    static native long[] nativeRegionOpen(String path);
    static native byte[] nativeRegionTile(long handle, int level, int col, int row, Token token);
    static native void nativeRegionClose(long handle);
    private VipsBridge() {}
    static native String nativeBuild(String inputPath, String dziBase, Token token, int forcedOrientation);
    static native String nativePreview(String inputPath, String outputPng, Token token);
}
