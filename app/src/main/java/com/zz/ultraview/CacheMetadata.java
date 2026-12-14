package com.zz.ultraview;

import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Properties;
import java.util.UUID;

/** Private on-disk index and checkpoint metadata. Each update is self-contained and atomic. */
final class CacheMetadata {
    private CacheMetadata(){}
    static Properties read(File file){
        Properties p=new Properties();
        if(!file.isFile()||file.length()>64*1024||Files.isSymbolicLink(file.toPath()))return p;
        try(FileInputStream in=new FileInputStream(file)){p.load(in);return p;}
        catch(IOException|IllegalArgumentException e){return new Properties();}
    }
    static void write(File file,Properties p)throws IOException{
        File directory=file.getParentFile();
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("无法创建缓存索引目录");
        File temp=new File(directory,".meta-"+UUID.randomUUID());
        try{
            try(FileOutputStream out=new FileOutputStream(temp)){p.store(out,null);out.getFD().sync();}
            rename(temp,file);
        }finally{temp.delete();}
    }
    static void rename(File from,File to)throws IOException{
        try{Os.rename(from.getPath(),to.getPath());}
        catch(android.system.ErrnoException e){throw new IOException("无法原子保存本地缓存",e);}
        syncDirectory(to.getParentFile());
        if(!from.getParentFile().equals(to.getParentFile()))syncDirectory(from.getParentFile());
    }
    static void syncDirectory(File dir){
        FileDescriptor fd=null;
        try{
            fd=Os.open(dir.getPath(),OsConstants.O_RDONLY,0);
            Os.fsync(fd);
        }catch(android.system.ErrnoException ignored){
            // Some filesystems cannot sync directory descriptors. The atomic rename still applies.
        }finally{if(fd!=null)try{Os.close(fd);}catch(android.system.ErrnoException ignored){}}
    }
    static long number(Properties p,String name,long fallback){
        try{return Long.parseLong(p.getProperty(name,""));}
        catch(NumberFormatException e){return fallback;}
    }
}
