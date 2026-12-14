package com.zz.ultraview;

/** TIFF viewport source. Opens and reads on workers; owns its underlying native file descriptor. */
final class RegionPyramid implements AutoCloseable {
    final int width, height, minLevel, maxLevel;
    private final long mask;
    private long handle;

    private RegionPyramid(long[] info) {
        handle = info[0];
        width = (int)info[1];
        height = (int)info[2];
        mask = info[3];
        minLevel = Long.numberOfTrailingZeros(mask);
        maxLevel = Long.SIZE - 1 - Long.numberOfLeadingZeros(mask);
    }

    /** Null means the original is not safely region-decodable; fall back to materialization. */
    static RegionPyramid open(String path) {
        long[] info = VipsBridge.nativeRegionOpen(path);
        return info == null ? null : new RegionPyramid(info);
    }

    boolean supportsLevel(int level) {
        return level >= minLevel && level <= maxLevel && (mask & (1L << level)) != 0;
    }

    String manifest() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Image xmlns=\"http://schemas.microsoft.com/deepzoom/2008\" TileSize=\"256\" Overlap=\"1\" Format=\"png\"><Size Width=\""
                + width + "\" Height=\"" + height + "\"/></Image>";
    }

    // close cannot invalidate a live native read. Callers must close this on a worker.
    synchronized byte[] tile(int level, int col, int row, VipsBridge.Token token) {
        if (handle == 0 || !supportsLevel(level) || col < 0 || row < 0) return null;
        return VipsBridge.nativeRegionTile(handle, level, col, row, token);
    }

    @Override public synchronized void close() {
        if (handle != 0) {
            VipsBridge.nativeRegionClose(handle);
            handle = 0;
        }
    }
}
