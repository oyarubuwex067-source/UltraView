package android.graphics;

/** Test-only bitmap stand-in for exercising the actual exporter on a standard JDK. */
public final class Bitmap {
    private final int width;
    private final int height;
    private int[] pixels;
    public Bitmap(int width, int height, int[] pixels) { this.width=width; this.height=height; this.pixels=pixels; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public void getPixels(int[] dst, int offset, int stride, int x, int y, int w, int h) {
        for (int row=0; row<h; row++) System.arraycopy(pixels, (y+row)*width+x, dst, offset+row*stride, w);
    }
    public void recycle() { pixels=null; }
}
