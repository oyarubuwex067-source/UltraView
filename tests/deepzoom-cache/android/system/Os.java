package android.system;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
public final class Os {
    public static long bytesRead;
    public static String readlink(String path)throws ErrnoException{return "/storage/emulated/0/DCIM/source.tif";}
    public static FileDescriptor open(String path,int flags,int mode)throws ErrnoException{
        throw new ErrnoException(new IOException("Directory fsync intentionally omitted in host stub"));
    }
    public static void fsync(FileDescriptor fd){}
    public static void close(FileDescriptor fd)throws ErrnoException{}
    public static void rename(String from,String to)throws ErrnoException{
        try{Files.move(Path.of(from),Path.of(to),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        catch(IOException e){throw new ErrnoException(e);}
    }
    public static StructStat fstat(FileDescriptor f)throws ErrnoException{
        Path p=ParcelFileDescriptor.of(f).file.toPath();
        try{
            return new StructStat(p.toFile(),Files.getLastModifiedTime(p),(FileTime)Files.getAttribute(p,"unix:ctime"),
                                  ((Number)Files.getAttribute(p,"unix:ino")).longValue());
        }catch(IOException e){throw new ErrnoException(e);}
    }
    public static long lseek(FileDescriptor f,long offset,int whence)throws ErrnoException{
        try{return ParcelFileDescriptor.of(f).ra().getFilePointer();}
        catch(IOException e){throw new ErrnoException(e);}
    }
    public static int pread(FileDescriptor f,byte[] bytes,int offset,int length,long pos)throws ErrnoException,InterruptedIOException{
        var handle=ParcelFileDescriptor.of(f).ra();
        try{handle.seek(pos);return read(f,bytes,offset,length);}
        catch(IOException e){throw new ErrnoException(e);}
    }
    public static int read(FileDescriptor f,byte[] bytes,int offset,int length)throws ErrnoException,InterruptedIOException{
        try{int n=ParcelFileDescriptor.of(f).ra().read(bytes,offset,length);if(n>0)bytesRead+=n;return n;}
        catch(IOException e){throw new ErrnoException(e);}
    }
}
