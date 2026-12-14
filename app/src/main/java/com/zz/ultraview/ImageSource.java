package com.zz.ultraview;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.File;

interface ImageSource extends AutoCloseable {
    int width(); int height();
    Bitmap read(int x, int y, int w, int h, int sample) throws IOException;
    void close();
    static ImageSource open(ParcelFileDescriptor fd, File cacheRoot, ScanlineSource.Progress progress) throws IOException {
        // Duplicate the descriptor for signature inspection; reset shared file offset.
        byte[] header = new byte[4];
        try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.getFileDescriptor()))) {
            new DataInputStream(in).readFully(header);
            in.getChannel().position(0);
        } catch (Exception e) { fd.close(); throw new IOException("需要支持随机访问的本地文件", e); }
        boolean tiff = (header[0]=='I' && header[1]=='I' && (header[2]==42 || header[2]==43) && header[3]==0)
                || (header[0]=='M' && header[1]=='M' && header[2]==0 && (header[3]==42 || header[3]==43));
        if(!tiff) return ScanlineSource.open(fd,cacheRoot,progress);
        try {return new TiffTileCache(new TiffSource(fd),cacheRoot);}
        catch (IOException | RuntimeException | LinkageError e) {
            try{fd.close();}catch(IOException close){e.addSuppressed(close);}
            throw new IOException("无法打开此 TIFF："+e.getMessage(),e);
        }
    }
}
final class TiffSource implements ImageSource {
    static {System.loadLibrary("ultraview");}
    private final ParcelFileDescriptor fd;
    private long handle; private final int w,h;
    TiffSource(ParcelFileDescriptor fd) throws IOException {
        this.fd=fd; handle=nativeOpen(fd.getFd());
        if(handle==0) throw new IOException("TIFF 打开失败");
        long dim=nativeSize(handle); w=(int)(dim>>>32); h=(int)dim;
        if(w<=0 || h<=0){nativeClose(handle);handle=0;throw new IOException("不支持的 TIFF 尺寸");}
    }
    public int width(){return w;} public int height(){return h;}
    public Bitmap read(int x,int y,int width,int height,int sample) throws IOException {
        int ow=(int)(((long)width+sample-1)/sample), oh=(int)(((long)height+sample-1)/sample);
        Bitmap out=Bitmap.createBitmap(ow,oh,Bitmap.Config.ARGB_8888);
        String err=nativeRead(handle,x,y,width,height,sample,out);
        if(err!=null){out.recycle();throw new IOException(err);} return out;
    }
    public void close(){if(handle!=0){nativeClose(handle);handle=0;}try{fd.close();}catch(IOException ignored){}}
    private static native long nativeOpen(int fd);
    private static native long nativeSize(long ptr);
    private static native String nativeRead(long ptr,int x,int y,int w,int h,int sample,Bitmap out);
    private static native void nativeClose(long ptr);
}
