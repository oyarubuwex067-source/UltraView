package com.zz.ultraview;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;

public final class VipsBridge {
    static { System.loadLibrary("ultraview_vips"); }
    interface Token {
        boolean isCancelled();
        void progress(int value);
    }
    static native String nativeBuild(String input, String base, Token token, int orientation);
    static native String nativePreview(String input, String path, Token token);
    static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    static void success(String failure) { require(failure == null, failure); }

    public static void main(String[] args) throws Exception {
        final Path root = Path.of(args[0]);
        final BufferedImage original = new BufferedImage(777, 513, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < original.getHeight(); ++y) {
            for (int x = 0; x < original.getWidth(); ++x) {
                original.setRGB(x, y, ((x & 255) << 16) | (((31 + y) & 255) << 8) | ((x + y) & 255));
            }
        }
        Path png = root.resolve("generic-no-suffix");
        ImageIO.write(original, "PNG", png.toFile());
        Token token = new Token() {
            public boolean isCancelled() { return false; }
            public void progress(int value) { require(value >= 0 && value <= 100, "invalid progress"); }
        };
        final String source = png.toString();
        success(nativeBuild(source, root.resolve("image").toString(), token, 0));
        String dzi = Files.readString(root.resolve("image.dzi"));
        require(dzi.contains("Width=\"777\"") && dzi.contains("Height=\"513\"") &&
                dzi.contains("TileSize=\"256\"") && dzi.contains("Overlap=\"1\""), dzi);
        BufferedImage tile = ImageIO.read(root.resolve("image_files/10/1_1.png").toFile());
        require(tile.getRGB(0, 0) == original.getRGB(255, 255), "overlap/colour mismatch");
        success(nativeBuild(source, root.resolve("rotated").toString(), token, 6));
        String rotated = Files.readString(root.resolve("rotated.dzi"));
        require(rotated.contains("Width=\"513\"") && rotated.contains("Height=\"777\""), rotated);
        BufferedImage rt = ImageIO.read(root.resolve("rotated_files/10/0_0.png").toFile());
        require(rt.getRGB(0, 0) == original.getRGB(0, 512), "rotation corner mismatch");
        final BufferedImage mono16 = new BufferedImage(129, 65, BufferedImage.TYPE_USHORT_GRAY);
        for (int y = 0; y < 65; ++y) for (int x = 0; x < 129; ++x)
            mono16.getRaster().setSample(x, y, 0, x * 511);
        Path fullDepth = root.resolve("gray16.png");
        ImageIO.write(mono16, "PNG", fullDepth.toFile());
        success(nativeBuild(fullDepth.toString(), root.resolve("gray").toString(), token, 0));
        BufferedImage gray = ImageIO.read(root.resolve("gray_files/8/0_0.png").toFile());
        require(gray.getColorModel().getComponentSize(0) == 8, "16-bit input must produce 8-bit display tiles");
        require((gray.getRGB(0,0)&255)==0 && (gray.getRGB(64,0)&255)>90 &&
                (gray.getRGB(64,0)&255)<170 && (gray.getRGB(128,0)&255)>=250,
                "range-aware gray16 to display conversion");
        Token cancel = new Token() {
            public boolean isCancelled() { return true; }
            public void progress(int value) { throw new AssertionError("already cancelled"); }
        };
        require(nativeBuild(source, root.resolve("cancel").toString(), cancel, 0) != null &&
                !Files.exists(root.resolve("cancel.dzi")), "cancelled build emitted descriptor");
        Path preview = root.resolve("preview.png");
        success(nativePreview(source, preview.toString(), token));
        require(ImageIO.read(preview.toFile()).getWidth() == 777, "preview must not upscale");
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        try (var out = ImageIO.createImageOutputStream(encoded)) {
            writer.setOutput(out);
            ImageWriteParam p = writer.getDefaultWriteParam();
            p.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
            writer.write(null, new IIOImage(original, null, null), p);
        } finally { writer.dispose(); }
        Path progressive = root.resolve("progressive.jpg");
        byte[] jpeg = encoded.toByteArray();
        // Standard little-endian EXIF APP1 orientation=6; no proprietary bytes.
        byte[] exif = {(byte)255,(byte)225,0,34,69,120,105,102,0,0,
                73,73,42,0,8,0,0,0,1,0,18,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0};
        try (var stream = Files.newOutputStream(progressive)) {
            stream.write(jpeg,0,2); stream.write(exif); stream.write(jpeg,2,jpeg.length-2);
        }
        require("UV_NEEDS_BOUNDED_CODEC:6".equals(
                nativeBuild(progressive.toString(), root.resolve("unsupported").toString(), token, 0)),
                "progressive JPEG must report original orientation for bounded fallback");
        System.out.println("PASS actual JNI DZI 256/1/no-extension source, exact tile overlap and sRGB pixel, forced EXIF6, 16-bit input conversion, cancellation, preview, and progressive EXIF6 fallback");
    }
}
