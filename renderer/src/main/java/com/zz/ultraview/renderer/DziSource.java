package com.zz.ultraview.renderer;

import java.io.*;
import java.util.function.BooleanSupplier;
import java.util.regex.*;

/** One immutable DZI binding. Callbacks may run concurrently on WebView workers. */
public abstract class DziSource {
    private static final Pattern TILE = Pattern.compile("image_files/([0-9]{1,2})/([0-9]{1,10})_([0-9]{1,10})\\.png");

    /** A trusted, app-owned directory with image.dzi and image_files/. */
    public static DziSource directory(File root) {
        if (root == null) throw new NullPointerException("root");
        return new DziSource() {
            @Override protected InputStream descriptor() throws IOException {
                return new FileInputStream(new File(root, "image.dzi"));
            }
            @Override protected InputStream tile(int level, int x, int y, BooleanSupplier cancelled)
                    throws IOException {
                return new FileInputStream(new File(root, "image_files/" + level + "/" + x + "_" + y + ".png"));
            }
        };
    }

    protected abstract InputStream descriptor() throws IOException;
    protected abstract InputStream tile(int level, int x, int y, BooleanSupplier cancelled) throws IOException;
    protected int minimumLevel() { return -1; }
    /** Called on the UI thread. Schedule blocking cleanup on a worker. */
    protected void onDetach() {}

    final InputStream open(String name, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) return null;
        InputStream stream;
        if ("image.dzi".equals(name)) {
            stream = descriptor();
        } else {
            Matcher m = TILE.matcher(name);
            if (!m.matches()) return null;
            int level, x, y;
            try {
                level = Integer.parseInt(m.group(1));
                x = Integer.parseInt(m.group(2));
                y = Integer.parseInt(m.group(3));
            } catch (NumberFormatException overflow) { return null; }
            stream = tile(level, x, y, cancelled);
        }
        if (stream != null && cancelled.getAsBoolean()) {
            stream.close();
            return null;
        }
        return stream;
    }
}
