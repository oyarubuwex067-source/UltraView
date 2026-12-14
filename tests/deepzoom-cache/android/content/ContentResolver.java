package android.content;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.util.Arrays;
public final class ContentResolver {
    public final File file;
    public boolean opaque;
    public ContentResolver(File file){this.file=file;}
    public ParcelFileDescriptor openFileDescriptor(Uri uri,String access)throws IOException{return new ParcelFileDescriptor(file,opaque);}
    public Cursor query(Uri uri,String[] names,String selection,String[] args,String sort){
        long size=file.length(), modified=file.lastModified();
        return new Cursor(){
            public boolean moveToFirst(){return true;}
            public int getColumnIndex(String key){return Arrays.asList(names).indexOf(key);}
            public boolean isNull(int i){return false;}
            public String getString(int i){return file.getName();}
            public long getLong(int i){return i==1?size:modified;}
            public void close(){}
        };
    }
}
