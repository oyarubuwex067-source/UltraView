package com.zz.ultraview;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

public final class Check {
    static void require(boolean state,String what) { if(!state) throw new AssertionError(what); }
    static int pixel(int x,int y) {
        return 0xff000000|((x&255)<<16)|(((y+31)&255)<<8)|((x+y)&255);
    }
    static BufferedImage at(RegionPyramid p,int level,int x,int y) throws Exception {
        byte[] result=p.tile(level,x,y,null);
        require(result!=null,"missing tile " + level + "/" +x+"_"+y);
        return ImageIO.read(new ByteArrayInputStream(result));
    }
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]), source=dir.resolve("pyramid");
        require(RegionPyramid.open(dir.resolve("strips").toString())==null,"strip TIFF should remain on full path");
        try(RegionPyramid p=RegionPyramid.open(source.toString())) {
            require(p!=null && p.width==777 && p.height==513 && p.maxLevel==10 && p.minLevel==7,"BigTIFF source and reduced levels");
            Files.delete(source); // verify native descriptor keeps source reachable after original name disappears
            BufferedImage a=at(p,10,0,0), b=at(p,10,1,0), c=at(p,10,3,2);
            require(a.getWidth()==257 && a.getHeight()==257 && b.getWidth()==258 && c.getWidth()==10 && c.getHeight()==2,"overlap and edge dimensions");
            require(a.getRGB(255,11)==b.getRGB(0,11) && b.getRGB(0,11)==pixel(255,11) &&
                    c.getRGB(9,1)==pixel(776,512),"exact full-resolution overlap and edge pixels");
            BufferedImage i=at(p,8,0,0), s=at(p,7,0,0);
            require(i.getWidth()==195 && i.getHeight()==129 && i.getRGB(194,128)==pixel(194,128),"exact embedded SubIFD");
            require(s.getWidth()==98 && s.getHeight()==65 && s.getRGB(97,64)==pixel(194,128),"bounded 2x reduction preserves edge ceiling");
            require(p.tile(6,0,0,null)==null && !p.supportsLevel(6),"do not advertise massive scan as a viewport tile");
            require(p.tile(10,0,0,new VipsBridge.Token(){
                public boolean isCancelled(){return true;}
                public void progress(int value){throw new AssertionError("region should not fake progress");}
            })==null,"already-cancelled request");
        }
        Path rotated=dir.resolve("rotated");
        require(VipsBridge.nativeDimensions(rotated.toString())==((513L<<32)|777L),"oriented header dimensions");
        try(RegionPyramid p=RegionPyramid.open(rotated.toString())) {
            require(p!=null && p.width==513 && p.height==777,"oriented region manifest");
            BufferedImage r=at(p,p.maxLevel,0,0);
            require(r.getRGB(0,0)==pixel(0,512) && r.getRGB(51,62)==pixel(62,461),"upright rotated samples");
        }
        Path big=dir.resolve("giant.tif");
        if(Files.exists(big)) {
            final long start=System.nanoTime();
            try(RegionPyramid p=RegionPyramid.open(big.toString())) {
                require(p!=null && p.width==33024 && p.height==32768,"giant BigTIFF dimensions");
                final long opened=System.nanoTime();
                BufferedImage r=at(p,p.maxLevel,128,127);
                final long tile=System.nanoTime();
                int x=33023,y=32767;
                int expected=((128+(x/64+y/64)%128)<<24)|(((x/16+3*(y/64))%256)<<16)|
                        (((y/32+5*(x/64))%256)<<8)|(((x/16)^(y/16))%256);
                require(r.getRGB(r.getWidth()-1,r.getHeight()-1)==expected,"exact RGBA physically above 4 GiB");
                System.out.printf("GIANT Java host, open %.2f ms, far tile encode + ImageIO decode %.2f ms%n",
                    (opened-start)/1e6,(tile-opened)/1e6);
            }
        }
        System.out.println("PASS production JNI region: BigTIFF SubIFD & Classic TIFF rotation, bounded lower level, full exact overlap, odd edge, fd lifetime, strip rejection, cancellation");
    }
}
