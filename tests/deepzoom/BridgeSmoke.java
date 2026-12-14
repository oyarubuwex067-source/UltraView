package com.zz.ultraview;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

final class BridgeSmoke {
    static final class Monitor implements VipsBridge.Token {
        final boolean cancel;
        volatile int last = -1;
        Monitor(boolean cancel) { this.cancel = cancel; }
        public boolean isCancelled() { return cancel; }
        public void progress(int value) {
            if (value < 0 || value > 100) throw new IllegalStateException("invalid progress");
            last = value;
        }
    }

    static void need(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    static void decode(Path fixture, Path dir) throws Exception {
        var monitor = new Monitor(false);
        Path dest = dir.resolve(fixture.getFileName().toString());
        Files.createDirectories(dest);
        String error=VipsBridge.nativeBuild(fixture.toString(), dest.resolve("image").toString(), monitor, 0);
        need(error == null, "Native build " + fixture + ": " + error);
        need(monitor.last == 100, "Native build lacks final progress");
        var xml = Files.readString(dest.resolve("image.dzi"));
        need(xml.contains("TileSize=\"256\"") && xml.contains("Overlap=\"1\"") &&
             xml.contains("Format=\"png\"") && xml.contains("Width=\"777\"") &&
             xml.contains("Height=\"513\""), "DZI descriptor: " + xml);
        BufferedImage first=ImageIO.read(dest.resolve("image_files/10/0_0.png").toFile());
        BufferedImage last=ImageIO.read(dest.resolve("image_files/10/3_2.png").toFile());
        need(first.getWidth()==257 && first.getHeight()==257 && last.getWidth()==10 &&
             last.getHeight()==2, "Highest-level overlap and edge");
        var previewMonitor = new Monitor(false);
        Path preview=dest.resolve("preview.png");
        error=VipsBridge.nativePreview(fixture.toString(),preview.toString(),previewMonitor);
        need(error==null && Files.isRegularFile(preview) && previewMonitor.last==100,
             "Native preview " + fixture + ": " + error);
        if(fixture.getFileName().toString().endsWith(".png")) {
            BufferedImage original=ImageIO.read(fixture.toFile());
            for(int y=0;y<first.getHeight();y++) for(int x=0;x<first.getWidth();x++)
                need(first.getRGB(x,y)==original.getRGB(x,y),"Native PNG first tile pixel mismatch");
            for(int y=0;y<last.getHeight();y++) for(int x=0;x<last.getWidth();x++)
                need(last.getRGB(x,y)==original.getRGB(x+767,y+511),"Native PNG corner pixel mismatch");
        }
        System.out.println("PASS native build and preview: " + fixture.getFileName());
    }

    static void fallback(Path path, Path dir, int orientation) throws Exception {
        String error=VipsBridge.nativeBuild(path.toString(),dir.resolve("blocked").toString(),new Monitor(false),0);
        need(("UV_NEEDS_BOUNDED_CODEC:"+orientation).equals(error),
             "expected bounded fallback " + path.getFileName() + " but got " + error);
        need(!Files.exists(dir.resolve("blocked.dzi")), "Wrongly started progressive/Adam7 dzsave");
        System.out.println("PASS bounded decoder dispatch: " + path.getFileName());
    }

    public static void main(String[] args) throws Exception {
        Path root=Path.of(args[0]).toAbsolutePath();
        for(int i=0;i<4;i++) decode(Path.of(args[i+1]).toAbsolutePath(),root);
        fallback(Path.of(args[5]).toAbsolutePath(),root,6);
        fallback(Path.of(args[6]).toAbsolutePath(),root,1);
        String cancelled=VipsBridge.nativeBuild(Path.of(args[1]).toAbsolutePath().toString(),
              root.resolve("cancelled").toString(),new Monitor(true),0);
        need(cancelled!=null && cancelled.contains("cancelled") && !Files.exists(root.resolve("cancelled.dzi")),
             "Build should stop before publication");
        System.out.println("PASS native cancel before commit");
    }
}
