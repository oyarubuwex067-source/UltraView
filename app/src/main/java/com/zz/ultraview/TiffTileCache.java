package com.zz.ultraview;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.StatFs;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;

final class TiffTileCache implements ImageSource {
    private final ImageSource source;
    private final File dir;
    private long diskBytes;
    TiffTileCache(ImageSource source, File parent) {
        this.source = source;
        File candidate = null;
        try {
            candidate = File.createTempFile("tiff-tiles-", ".cache", parent);
            if (!candidate.delete() || !candidate.mkdir()) candidate = null;
        } catch (IOException | SecurityException ignored) {}
        dir = candidate;
    }
    public int width() {return source.width();}
    public int height() {return source.height();}
    public Bitmap read(int x,int y,int w,int h,int sample) throws IOException {
        // Fixed viewer tiles and levels are cached losslessly. Export requests
        // of other shapes go straight to the original source.
        final long unscaled = 384L * sample;
        if (dir == null || x%unscaled != 0 || y%unscaled != 0 ||
                w != Math.min(unscaled, width()-(long)x) ||
                h != Math.min(unscaled, height()-(long)y))
            return source.read(x,y,w,h,sample);
        File f = new File(dir, sample+"-"+x+"-"+y+".png");
        if (f.isFile()) {
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(),opts);
            if (b != null) {f.setLastModified(System.currentTimeMillis());return b;}
            long badSize = f.length();
            if(f.delete())diskBytes-=badSize;
        }
        Bitmap b=source.read(x,y,w,h,sample);
        try {
            long free = new StatFs(dir.getPath()).getAvailableBytes();
            // Cache is disposable. It must not monopolize disk or limit input dimensions.
            long budget = Math.min(512L<<20, free/8);
            long reserve = ((long)b.getWidth()*b.getHeight()+1024)*5;
            if (free > (128L<<20) && budget >= reserve) {
                if(diskBytes+reserve > budget) {
                    File[] files=dir.listFiles();
                    if(files!=null){
                        Arrays.sort(files,Comparator.comparingLong(File::lastModified));
                        for (File old:files) {
                            long n=old.length();
                            if(old.delete()) diskBytes-=n;
                            if(diskBytes+reserve<=budget) break;
                        }
                    }
                }
                if(diskBytes+reserve<=budget) {
                    File tmp=File.createTempFile("writing-", ".png",dir);
                    try {
                        boolean ok;
                        try(FileOutputStream out=new FileOutputStream(tmp)){
                            ok=b.compress(Bitmap.CompressFormat.PNG,100,out);
                        }
                        if(ok && tmp.renameTo(f))diskBytes+=f.length();
                    } finally {tmp.delete();}
                }
            }
        } catch(IOException | IllegalArgumentException | SecurityException ignored) {}
        return b;
    }
    public void close(){
        if(dir!=null){File[] files=dir.listFiles();if(files!=null)for(File f:files)f.delete();dir.delete();}
        source.close();
    }
}
