package com.zz.ultraview;
import android.os.ParcelFileDescriptor;
final class ScanlineSource implements AutoCloseable {
    interface Progress {boolean process(int done,int total);}
    static int opens;
    final ParcelFileDescriptor fd;
    private ScanlineSource(ParcelFileDescriptor fd){this.fd=fd;}
    static ScanlineSource open(ParcelFileDescriptor fd,java.io.File dir,Progress p){opens++;return new ScanlineSource(fd);}
    int width(){return 1;}
    int height(){return 1;}
    public void close()throws java.io.IOException{fd.close();}
}
