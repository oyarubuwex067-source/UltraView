package android.graphics;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;
import java.io.File;
import java.io.IOException;

public final class BitmapFactory {
    public static final class Options {
        public Bitmap.Config inPreferredConfig;
        public boolean inScaled,inJustDecodeBounds;
        public int outWidth,outHeight;
        public String outMimeType;
    }
    public static Bitmap decodeFile(String path,Options options) {
        try(ImageInputStream stream=ImageIO.createImageInputStream(new File(path))) {
            var readers=ImageIO.getImageReaders(stream);
            if(!readers.hasNext()) return null;
            var reader=readers.next();
            try {
                reader.setInput(stream);
                options.outWidth=reader.getWidth(0);
                options.outHeight=reader.getHeight(0);
                options.outMimeType="image/"+reader.getFormatName().toLowerCase(java.util.Locale.ROOT);
                if(options.inJustDecodeBounds) return null;
                int w=options.outWidth,h=options.outHeight;
                return new Bitmap(w,h,reader.read(0).getRGB(0,0,w,h,null,0,w));
            } finally { reader.dispose(); }
        } catch(IOException e) { return null; }
    }
}
