package com.zz.ultraview;

import android.graphics.Bitmap;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Bounded-memory PNG export of the decoded sRGB/ARGB image. */
final class ImageExporter {
    interface Progress {
        /** Return false to cancel. Called on the worker thread, including before the first row. */
        boolean onRowsWritten(int rowsWritten, int totalRows);
    }

    private static final int TILE = 256;
    private static final int TILE_COUNT = 32; // 8 MiB of ARGB pixels.
    private static final int BAND_BYTES = 8 * 1024 * 1024;
    private static final int CHUNK_SIZE = 32768;
    private static final byte[] SIGNATURE = {(byte)137, 80, 78, 71, 13, 10, 26, 10};
    private static final int IHDR = 0x49484452, SRGB = 0x73524742, IDAT = 0x49444154, IEND = 0x49454e44;

    private ImageExporter() {}

    /**
     * Writes RGBA8 PNG without materializing the complete source or output image. Caller owns
     * and serializes access to both input and output; on failure the destination may be partial.
     * Resizing uses center-aligned alpha-aware bilinear sampling within the crop rectangle.
     * The crop is never changed or silently downscaled. Export is independent of viewer zoom.
     */
    static void writePng(ImageSource source, int left, int top, int cropWidth, int cropHeight,
                         int outputWidth, int outputHeight, OutputStream output, Progress progress)
            throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(output, "output");
        if (left < 0 || top < 0 || cropWidth <= 0 || cropHeight <= 0 ||
                (long)left + cropWidth > source.width() || (long)top + cropHeight > source.height() ||
                outputWidth <= 0 || outputHeight <= 0) {
            throw new IllegalArgumentException("Invalid image crop or output dimensions");
        }

        checkProgress(progress, 0, outputHeight);
        DataOutputStream out = new DataOutputStream(output);
        out.write(SIGNATURE);
        byte[] header = new byte[13];
        setInt(header, 0, outputWidth);
        setInt(header, 4, outputHeight);
        header[8] = 8;  // 8 bits per channel.
        header[9] = 6;  // RGBA.
        writeChunk(out, IHDR, header, header.length);
        writeChunk(out, SRGB, new byte[] {0}, 1); // Perceptual rendering intent.

        long rowBytes = 4L * outputWidth;
        PixelSource pixels = new PixelSource(source);
        ChunkedIdat idat = new ChunkedIdat(out);
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        DeflaterOutputStream compressed = new DeflaterOutputStream(idat, deflater, CHUNK_SIZE);
        try {
            if (rowBytes <= BAND_BYTES) {
                int rowSize = (int)rowBytes;
                int bandRows = Math.min(outputHeight, Math.min(64, BAND_BYTES / rowSize));
                byte[] band = new byte[rowSize * bandRows];
                int y = 0;
                while (y < outputHeight) {
                    int rows = Math.min(bandRows, outputHeight - y);
                    // Draw columns before moving to the next horizontal band. Nearby output
                    // rows share source tiles even when a wide image exceeds the tile cache.
                    int x = 0;
                    while (x < outputWidth) {
                        checkInterrupted();
                        int cols = Math.min(TILE, outputWidth - x);
                        for (int dy = 0; dy < rows; dy++) {
                            fill(pixels, band, dy * rowSize + 4 * x, left, top,
                                    cropWidth, cropHeight, outputWidth, outputHeight, x, y + dy, cols);
                        }
                        x += cols;
                    }
                    for (int dy = 0; dy < rows; dy++) {
                        int offset = dy * rowSize;
                        filterSub(band, offset, rowSize, 0);
                        compressed.write(1);
                        compressed.write(band, offset, rowSize);
                    }
                    y += rows;
                    checkProgress(progress, y, outputHeight);
                }
            } else {
                // A row wider than the scratch memory budget is streamed in small pieces.
                byte[] part = new byte[CHUNK_SIZE];
                for (int y = 0; y < outputHeight; y++) {
                    int prev = 0;
                    compressed.write(1);
                    for (int x = 0; x < outputWidth;) {
                        checkInterrupted();
                        int n = Math.min(outputWidth - x, part.length / 4);
                        fill(pixels, part, 0, left, top, cropWidth, cropHeight, outputWidth, outputHeight, x, y, n);
                        prev = filterSub(part, 0, 4 * n, prev);
                        compressed.write(part, 0, 4 * n);
                        x += n;
                    }
                    checkProgress(progress, y + 1, outputHeight);
                }
            }
            compressed.finish();
            idat.finish();
            writeChunk(out, IEND, new byte[0], 0);
            out.flush();
        } finally {
            deflater.end();
        }
    }

    private static void fill(PixelSource pixels, byte[] dest, int offset,
                             int left, int top, int cropW, int cropH, int outW, int outH,
                             int x, int y, int count) throws IOException {
        double yMapped = coordinate(y, cropH, outH);
        int y0 = (int)yMapped;
        int y1 = Math.min(y0 + 1, cropH - 1);
        double fy = yMapped - y0;
        for (int k = 0; k < count; k++) {
            double xMapped = coordinate(x + k, cropW, outW);
            int x0 = (int)xMapped;
            double fx = xMapped - x0;
            int argb = pixels.at(left + x0, top + y0);
            if (fx != 0 || fy != 0) {
                int x1 = Math.min(x0 + 1, cropW - 1);
                int right = fx == 0 ? argb : pixels.at(left + x1, top + y0);
                int lower = fy == 0 ? argb : pixels.at(left + x0, top + y1);
                int lowerRight = fy == 0 ? right : fx == 0 ? lower : pixels.at(left + x1, top + y1);
                argb = blend(argb, right, lower, lowerRight, fx, fy);
            }
            dest[offset++] = (byte)(argb >>> 16);
            dest[offset++] = (byte)(argb >>> 8);
            dest[offset++] = (byte)argb;
            dest[offset++] = (byte)(argb >>> 24);
        }
    }

    private static double coordinate(int n, int span, int output) {
        if (span == output) return n;
        return Math.max(0, Math.min(span - 1, ((n + 0.5) * span / output) - 0.5));
    }

    private static int blend(int p00, int p10, int p01, int p11, double fx, double fy) {
        double w0 = (1 - fx) * (1 - fy) * (p00 >>> 24);
        double w1 = fx * (1 - fy) * (p10 >>> 24);
        double w2 = (1 - fx) * fy * (p01 >>> 24);
        double w3 = fx * fy * (p11 >>> 24);
        double alpha = w0 + w1 + w2 + w3;
        int a = clampByte(alpha);
        if (a == 0) return 0;
        return a << 24 |
                channel(p00, p10, p01, p11, 16, w0, w1, w2, w3, alpha) << 16 |
                channel(p00, p10, p01, p11, 8, w0, w1, w2, w3, alpha) << 8 |
                channel(p00, p10, p01, p11, 0, w0, w1, w2, w3, alpha);
    }

    private static int channel(int p0, int p1, int p2, int p3, int shift,
                               double w0, double w1, double w2, double w3, double a) {
        return clampByte((((p0 >>> shift) & 255) * w0 + ((p1 >>> shift) & 255) * w1 +
                ((p2 >>> shift) & 255) * w2 + ((p3 >>> shift) & 255) * w3) / a);
    }

    private static int clampByte(double v) { return Math.max(0, Math.min(255, (int)Math.round(v))); }

    private static void checkProgress(Progress progress, int rows, int total) throws IOException {
        checkInterrupted();
        if (progress != null && !progress.onRowsWritten(rows, total)) {
            throw new InterruptedIOException("Image export cancelled");
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Image export interrupted");
    }

    private static final class PixelSource {
        private final ImageSource source;
        private final LinkedHashMap<Long, PixelTile> cache = new LinkedHashMap<>(36, 0.75f, true);
        private long previousKey = -1;
        private PixelTile previous;

        PixelSource(ImageSource source) { this.source = source; }

        int at(int x, int y) throws IOException {
            int tx = (x / TILE) * TILE, ty = (y / TILE) * TILE;
            long key = ((long)ty << 32) | (tx & 0xffffffffL);
            PixelTile tile = previousKey == key ? previous : cache.get(key);
            if (tile == null) {
                int w = Math.min(TILE, source.width() - tx);
                int h = Math.min(TILE, source.height() - ty);
                if (cache.size() >= TILE_COUNT) {
                    Map.Entry<Long, PixelTile> oldest = cache.entrySet().iterator().next();
                    cache.remove(oldest.getKey());
                }
                Bitmap decoded = source.read(tx, ty, w, h, 1);
                if (decoded == null) throw new IOException("Failed decoding source tile");
                try {
                    if (decoded.getWidth() != w || decoded.getHeight() != h) {
                        throw new IOException("Source decoder returned invalid tile dimensions");
                    }
                    tile = new PixelTile(w, h);
                    decoded.getPixels(tile.rgba, 0, w, 0, 0, w, h);
                } finally {
                    decoded.recycle();
                }
                cache.put(key, tile);
            }
            previousKey = key;
            previous = tile;
            return tile.rgba[(y - ty) * tile.width + x - tx];
        }
    }

    private static final class PixelTile {
        final int width;
        final int[] rgba;
        PixelTile(int width, int height) {
            this.width = width;
            this.rgba = new int[width * height];
        }
    }

    // PNG Sub filter, using explicit previous raw RGBA pixel so horizontally streamed pieces
    // yield the exact same byte stream as filtering a whole row.
    private static int filterSub(byte[] pixels, int offset, int length, int prev) {
        for (int p = offset, end = offset + length; p < end; p += 4) {
            int r = pixels[p] & 255, g = pixels[p + 1] & 255, b = pixels[p + 2] & 255, a = pixels[p + 3] & 255;
            pixels[p] = (byte)(r - (prev >>> 24));
            pixels[p + 1] = (byte)(g - (prev >>> 16));
            pixels[p + 2] = (byte)(b - (prev >>> 8));
            pixels[p + 3] = (byte)(a - prev);
            prev = r << 24 | g << 16 | b << 8 | a;
        }
        return prev;
    }

    private static void setInt(byte[] buf, int offset, int v) {
        buf[offset] = (byte)(v >>> 24);
        buf[offset + 1] = (byte)(v >>> 16);
        buf[offset + 2] = (byte)(v >>> 8);
        buf[offset + 3] = (byte)v;
    }

    private static void writeChunk(DataOutputStream out, int kind, byte[] data, int count) throws IOException {
        out.writeInt(count);
        out.writeInt(kind);
        out.write(data, 0, count);
        CRC32 crc = new CRC32();
        crc.update(kind >>> 24);
        crc.update(kind >>> 16);
        crc.update(kind >>> 8);
        crc.update(kind);
        crc.update(data, 0, count);
        out.writeInt((int)crc.getValue());
    }

    private static final class ChunkedIdat extends OutputStream {
        private final DataOutputStream output;
        private final byte[] chunk = new byte[CHUNK_SIZE];
        private int used;
        ChunkedIdat(DataOutputStream out) { output = out; }

        @Override public void write(int value) throws IOException {
            chunk[used++] = (byte)value;
            if (used == chunk.length) finish();
        }

        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            while (length > 0) {
                int n = Math.min(length, chunk.length - used);
                System.arraycopy(bytes, offset, chunk, used, n);
                offset += n;
                length -= n;
                used += n;
                if (used == chunk.length) finish();
            }
        }

        void finish() throws IOException {
            if (used > 0) {
                writeChunk(output, IDAT, chunk, used);
                used = 0;
            }
        }
    }
}
