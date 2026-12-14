package android.graphics;

public final class Bitmap {
    public enum Config { ARGB_8888 }
    private final int width, height;
    private int[] data;
    Bitmap(int w, int h, int[] data) { width=w; height=h; this.data=data; }
    public static Bitmap createBitmap(int w,int h,Config cfg) { return new Bitmap(w,h,new int[w*h]); }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public void getPixels(int[] dst,int o,int stride,int x,int y,int w,int h) {
        for(int i=0;i<h;i++) System.arraycopy(data,(i+y)*width+x,dst,o+i*stride,w);
    }
    public void setPixels(int[] src,int o,int stride,int x,int y,int w,int h) {
        for(int i=0;i<h;i++) System.arraycopy(src,o+i*stride,data,(i+y)*width+x,w);
    }
    public void recycle() { data=null; }
}
