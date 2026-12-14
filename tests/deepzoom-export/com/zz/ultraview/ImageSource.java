package com.zz.ultraview;
import android.graphics.Bitmap;
import java.io.IOException;
interface ImageSource {
    int width();
    int height();
    Bitmap read(int x, int y, int w, int h, int sample) throws IOException;
    void close();
}
