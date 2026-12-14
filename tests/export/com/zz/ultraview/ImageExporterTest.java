package com.zz.ultraview;

import android.graphics.Bitmap;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InterruptedIOException;
import javax.imageio.ImageIO;

/** Standard JDK smoke/regression suite; read PNGs with the unrelated Java ImageIO decoder. */
public final class ImageExporterTest {
    private interface Pixel { int value(int x, int y); }
    private record Source(int width, int height, Pixel pixel) implements ImageSource {
        @Override public Bitmap read(int x, int y, int w, int h, int sample) {
            check(sample == 1 && w <= 256 && h <= 256, "request exceeded tile budget");
            check(x >= 0 && y >= 0 && x+w <= width && y+h <= height, "tile out of range");
            int[] p = new int[w*h];
            for(int dy=0; dy<h; dy++) for(int dx=0; dx<w; dx++) p[dy*w+dx]=pixel.value(x+dx,y+dy);
            return new Bitmap(w,h,p);
        }
    }

    private static void check(boolean condition, String message) {
        if(!condition) throw new AssertionError(message);
    }

    private static BufferedImage export(Source src, int x, int y, int w, int h, int ow, int oh) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int[] done = {-1};
        ImageExporter.writePng(src,x,y,w,h,ow,oh,out,(rows,total)->{
            check(rows>done[0] && total==oh && rows<=total,"incorrect progress");
            done[0]=rows;
            return true;
        });
        check(done[0]==oh,"missing finished progress");
        BufferedImage img=ImageIO.read(new ByteArrayInputStream(out.toByteArray()));
        check(img != null && img.getWidth()==ow && img.getHeight()==oh,"output dimensions");
        return img;
    }

    private static int patterned(int x,int y) {
        int a=(x+y+17)&255, r=(x*13+y*11)&255, g=(x*7+y*37)&255, b=(x*53+y*17)&255;
        return a<<24|r<<16|g<<8|b;
    }

    public static void main(String[] args) throws Exception {
        Source s=new Source(741,629,ImageExporterTest::patterned);
        BufferedImage wideCrop=export(s,219,243,515,385,515,385);
        for(int y=0;y<385;y++) for(int x=0;x<515;x++) check(wideCrop.getRGB(x,y)==patterned(x+219,y+243),"incorrect exact crop pixel");

        Source alpha=new Source(3,1,(x,y)->x==0?0xffff0000:x==1?0x000000ff:0xff00ff00);
        BufferedImage resized=export(alpha,0,0,2,1,1,1);
        check(resized.getRGB(0,0)==0x80ff0000,"alpha-aware resize or right crop boundary");
        BufferedImage enlarged=export(alpha,2,0,1,1,3,4);
        for(int y=0;y<4;y++) for(int x=0;x<3;x++) check(enlarged.getRGB(x,y)==0xff00ff00,"upsampled crop edge");

        int overwide=2097153; // 8 MiB + 4-byte row: forces horizontally streamed output pieces.
        Source huge=new Source(overwide,2,ImageExporterTest::patterned);
        BufferedImage streamed=export(huge,0,0,overwide,2,overwide,2);
        for(int y=0;y<2;y++) for(int x=0;x<overwide;x++) check(streamed.getRGB(x,y)==patterned(x,y),"incorrect wide piece filter");

        boolean cancelled=false;
        try { ImageExporter.writePng(s,0,0,741,629,741,629,new ByteArrayOutputStream(),(rows,total)->rows==0); }
        catch(InterruptedIOException expected) { cancelled=true; }
        check(cancelled,"cancel ignored");

        boolean invalid=false;
        try { ImageExporter.writePng(s,740,0,Integer.MAX_VALUE,1,1,1,new ByteArrayOutputStream(),null); }
        catch(IllegalArgumentException expected) { invalid=true; }
        check(invalid,"overflowed crop accepted");
        System.out.println("PASS: exact RGBA, bilinear/crop edges, wide streamed PNG, cancellation, overflow validation");
    }
}
