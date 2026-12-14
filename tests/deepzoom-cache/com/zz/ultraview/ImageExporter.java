package com.zz.ultraview;
final class ImageExporter {
    interface Progress{boolean rows(int done,int total);}
    static void writePng(ScanlineSource i,int x,int y,int w,int h,int ow,int oh,
                         java.io.OutputStream out,Progress p)throws java.io.IOException{
        out.write(new byte[]{1,2,3,4,5});
    }
}
