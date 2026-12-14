package com.zz.ultraview.renderer;

import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;

public final class SourceTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws IOException {
        Path root = Paths.get(args[0]);
        Files.createDirectories(root.resolve("image_files/12"));
        Files.writeString(root.resolve("image.dzi"), "descriptor");
        Files.writeString(root.resolve("image_files/12/3_5.png"), "pixels");
        DziSource local = DziSource.directory(root.toFile());
        try (InputStream xml = local.open("image.dzi", () -> false);
             InputStream png = local.open("image_files/12/3_5.png", () -> false)) {
            check(new String(xml.readAllBytes()).equals("descriptor"));
            check(new String(png.readAllBytes()).equals("pixels"));
        }
        for (String path : new String[]{"../image.dzi", "/image.dzi", "image_files/../image.dzi",
                "image_files/12/3_5.jpeg", "image_files/12/3_5.png/..", "image_files/12/3_5.png%00",
                "image_files/12/-3_5.png", "image_files/12/2147483648_5.png", "image_files/100/3_5.png"}) {
            check(local.open(path, () -> false) == null);
        }
        class Remote extends DziSource {
            boolean cancelled, closed;
            int calls;
            protected InputStream descriptor() { throw new AssertionError(); }
            protected InputStream tile(int l, int x, int y, BooleanSupplier stop) {
                check(l == 12 && x == 3 && y == 5 && !stop.getAsBoolean());
                calls++;
                cancelled = true;
                return new ByteArrayInputStream(new byte[0]) {
                    @Override public void close() { closed = true; }
                };
            }
        }
        Remote source = new Remote();
        check(source.open("image_files/12/3_5.png", () -> true) == null && source.calls == 0);
        check(source.open("image_files/12/3_5.png", () -> source.cancelled) == null);
        check(source.closed && source.calls == 1);
        System.out.println("PASS: directory, invalid routes, numeric bounds, cancellation and late stream close");
    }
}
