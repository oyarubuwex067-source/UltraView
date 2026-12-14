package com.zz.ultraview;

import android.graphics.Bitmap;
import java.io.IOException;

/** Stand-in for the Android-facing ImageSource interface; app source is not used by the JVM harness. */
interface ImageSource {
    int width();
    int height();
    Bitmap read(int x, int y, int w, int h, int sample) throws IOException;
}
