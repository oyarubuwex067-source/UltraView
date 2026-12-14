package android.os;
import java.io.*;
import java.util.*;
public final class ParcelFileDescriptor implements AutoCloseable {
    public static final int MODE_READ_ONLY=1;
    private static final Map<FileDescriptor,ParcelFileDescriptor> ALL=new IdentityHashMap<>();
    private final RandomAccessFile ra;
    public final File file;
    public final boolean opaque;
    private final FileDescriptor fd;
    public ParcelFileDescriptor(File file,boolean opaque)throws IOException {
        this.file=file;this.opaque=opaque;ra=new RandomAccessFile(file,"r");fd=ra.getFD();ALL.put(fd,this);
    }
    public static ParcelFileDescriptor open(File f,int mode)throws IOException{return new ParcelFileDescriptor(f,false);}
    public static ParcelFileDescriptor dup(FileDescriptor fd)throws IOException{return open(ALL.get(fd).file,MODE_READ_ONLY);}
    public RandomAccessFile ra(){return ra;}
    public static ParcelFileDescriptor of(FileDescriptor fd){return ALL.get(fd);}
    public int getFd(){
        if(opaque)return -1;
        try{var field=FileDescriptor.class.getDeclaredField("fd");field.setAccessible(true);return field.getInt(fd);}
        catch(ReflectiveOperationException e){throw new AssertionError(e);}
    }
    public FileDescriptor getFileDescriptor(){return fd;}
    @Override public void close()throws IOException{ALL.remove(fd);ra.close();}
}
