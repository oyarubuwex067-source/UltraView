package com.zz.ultraview;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class Check {
    private static Method method(String name, Class<?>... parameters) throws Exception {
        Method method = LanDeepZoom.class.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static void verify(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toRealPath();
        Path generation = Files.createDirectories(root.resolve("pyramid"));
        Path tileLevel = Files.createDirectories(generation.resolve("image_files/30"));
        Path validTile = Files.write(tileLevel.resolve("123_456.png"), new byte[]{10});
        Path manifest = Files.writeString(generation.resolve("image.dzi"), "<Image/>");
        Path outside = Files.writeString(root.resolve("outside.txt"), "not shared");
        Path link = tileLevel.resolve("01_01.jpg");
        Files.createSymbolicLink(link, outside);

        Method file = method("acceptedFile", File.class, String.class);
        verify(file.invoke(null, generation.toFile(), "image.dzi").equals(manifest.toFile()),
                "manifest not accepted");
        verify(file.invoke(null, generation.toFile(), "image_files/30/123_456.png")
                .equals(validTile.toFile()), "valid tile not accepted");
        for (String path : new String[]{"image_files/30/01_01.jpg", "image_files/30/no.png",
                "../outside.txt", "image_files/30/../image.dzi", "image_files/30/0_0.svg",
                "image_files/30/0_0.png.bak", "other.txt"}) {
            verify(file.invoke(null, generation.toFile(), path) == null,
                    "unrelated file was accepted");
        }

        for (String address : new String[]{"0.0.0.0", "127.0.0.1", "8.8.8.8", "::1"}) {
            try {
                LanDeepZoom.start(InetAddress.getByName(address), null, null);
                throw new AssertionError("non-LAN bind was accepted");
            } catch (java.io.IOException expected) {
                verify(expected.getMessage().contains("IPv4"), "wrong validation branch");
            }
        }

        Method read = method("readLine", java.io.InputStream.class, int[].class);
        ByteArrayInputStream in = new ByteArrayInputStream(
                "Host: 192.168.2.12:4242\r\n".getBytes(StandardCharsets.US_ASCII));
        int[] remaining = {32};
        verify(read.invoke(null, in, remaining).equals("Host: 192.168.2.12:4242"),
                "header line was parsed incorrectly");
        verify(remaining[0] == 7, "header budget did not account for line ending");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Method write = method("writeHeaders", java.io.OutputStream.class, String.class, String.class,
                long.class, String.class);
        write.invoke(null, out, "200 OK", "image/png", 1L, "");
        String heads = out.toString(StandardCharsets.US_ASCII);
        verify(heads.contains("Content-Length: 1\r\n"), "unexpected length");
        verify(heads.contains("Cache-Control: no-store\r\n"), "missing no-store");
        verify(heads.contains("Referrer-Policy: no-referrer\r\n"), "missing referrer control");
        verify(heads.contains("connect-src 'self'"), "missing same-origin connection policy");
        verify(heads.endsWith("\r\n\r\n"), "headers not terminated");
        System.out.println("PASS: Deep Zoom share scope, read-only file allowlist, LAN bind, HTTP headers");
    }
}
