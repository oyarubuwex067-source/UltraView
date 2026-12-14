package com.zz.ultraview;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import javax.imageio.ImageIO;

public final class DziImageSourceTest {
    private static void check(boolean yes,String what) { if(!yes) throw new AssertionError(what); }
    private static int rgb(int x,int y) {
        return (((x+3*y)&255)<<24) | (((x*13+y*17)&255)<<16) | (((x*23+y*11)&255)<<8) | ((x*3+y*7)&255);
    }
    private static void fixtures(Path dir,int w,int h,int level) throws Exception {
        Path p=Files.createDirectories(dir.resolve("image_files").resolve(Integer.toString(level)));
        for(int y=0;y<(h+255)/256;y++) for(int x=0;x<(w+255)/256;x++) {
            int l=Math.max(0,x*256-1), t=Math.max(0,y*256-1);
            int r=Math.min(w,(x+1)*256+1), b=Math.min(h,(y+1)*256+1);
            BufferedImage i=new BufferedImage(r-l,b-t,BufferedImage.TYPE_INT_ARGB);
            for(int py=t;py<b;py++) for(int px=l;px<r;px++) {
                boolean overlap=px<x*256 || px>=(x+1)*256 || py<y*256 || py>=(y+1)*256;
                i.setRGB(px-l,py-t,overlap?0xfffe00fd:rgb(px,py));
            }
            check(ImageIO.write(i,"png",p.resolve(x+"_"+y+".png").toFile()),"write fixture");
        }
    }
    private static void sample(DziImageSource s,int x,int y,int w,int h,int factor) throws Exception {
        var out=s.read(x,y,w,h,factor);int ow=out.getWidth(),oh=out.getHeight();
        int[] px=new int[ow*oh];out.getPixels(px,0,ow,0,0,ow,oh);
        for(int j=0;j<oh;j++) for(int i=0;i<ow;i++) {
            check(px[j*ow+i]==rgb(x+Math.min(w-1,i*factor+factor/2),y+Math.min(h-1,j*factor+factor/2)),
                  "sample/overlap/alpha mismatch: "+i+","+j);
        }
        out.recycle();
    }
    public static void main(String[] args) throws Exception {
        Path temp=Files.createTempDirectory("dzi-export-check-");
        try {
            // Non-power-of-two dimensions, with 1 px of content on the far right and bottom.
            fixtures(temp,513,513,10);
            DziImageSource s=new DziImageSource(temp.toFile(),513,513);
            sample(s,252,251,261,262,1);
            sample(s,252,251,261,262,4);
            sample(s,8,7,4,4,3);
            sample(s,512,512,1,1,Integer.MAX_VALUE);
            var png=new ByteArrayOutputStream();
            ImageExporter.writePng(s,249,251,264,262,264,262,png,null);
            var decoded=ImageIO.read(new ByteArrayInputStream(png.toByteArray()));
            for(int y=0;y<262;y++) for(int x=0;x<264;x++) check(decoded.getRGB(x,y)==rgb(x+249,y+251),"PNG source/export mismatch");
            try { s.read(512,0,Integer.MAX_VALUE,1,1); throw new AssertionError("overflow bounds"); } catch(IOException expected) {}
            s.close();
            try { s.read(0,0,1,1,1); throw new AssertionError("read after close"); } catch(IOException expected) {}
            Files.delete(temp.resolve("image_files/10/2_2.png"));
            s=new DziImageSource(temp.toFile(),513,513);
            try { s.read(512,512,1,1,1); throw new AssertionError("missing tile"); } catch(IOException expected) {}
            ImageIO.write(new BufferedImage(6,6,BufferedImage.TYPE_INT_ARGB),"png",temp.resolve("image_files/10/2_2.png").toFile());
            try { s.read(512,512,1,1,1); throw new AssertionError("invalid tile dims"); } catch(IOException expected) {}
            s.close();
            Path one=Files.createDirectory(temp.resolve("one"));
            fixtures(one,1,1,0);
            s=new DziImageSource(one.toFile(),1,1);
            sample(s,0,0,1,1,1);
            s.close();
            System.out.println("PASS: deep zoom level selection, 1px right/bottom edges, overlap-free RGBA and PNG export, validation");
        } finally {
            try(var files=Files.walk(temp)) {
                for(Path p:files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
}
