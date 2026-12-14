package com.zz.ultraview;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Storage-neutral fingerprint primitives shared by the Android cache and JVM tests. */
final class CacheIdentity {
    static final int PROBE_BYTES=64*1024;
    private CacheIdentity() {}

    interface Read {int read(byte[] buffer,int offset,int length,long position)throws IOException;}
    interface Check {void check()throws IOException;}

    static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static String textKey(String value){return hex(digest().digest(value.getBytes(StandardCharsets.UTF_8)));}
    static String hex(byte[] digest){
        StringBuilder out=new StringBuilder(digest.length*2);
        for(byte b:digest)out.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        return out.toString();
    }
    // At most 320 KiB, enough to detect ordinary accidental changes when used together
    // with both local filesystem version timestamps and the document's version and length.
    // Never use probes as the sole identity or for untrusted document providers.
    static String probe(long size,Read read,Check check)throws IOException{
        if(size<1)throw new IOException("空图像文件");
        MessageDigest sha=digest();
        byte[] buf=new byte[(int)Math.min(size,PROBE_BYTES)];
        long last=size-buf.length, previous=-1;
        for(long pos:new long[]{0,last/4,last/2,last-last/4,last}){
            if(pos==previous)continue;
            previous=pos;
            int seen=0;
            while(seen<buf.length){
                check.check();
                int n=read.read(buf,seen,buf.length-seen,pos+seen);
                if(n<=0)throw new IOException("无法读完源图像采样");
                seen+=n;
            }
            sha.update(buf);
        }
        return hex(sha.digest());
    }
    static boolean trustedVersion(String authority,String fdPath,boolean regular,boolean document,long size,long providerSize,
                                  long providerModified,long changeSeconds,long changeNanos,long inode){
        return "com.android.externalstorage.documents".equals(authority)&&document&&regular&&
               size>0&&providerSize==size&&providerModified>0&&changeSeconds>0&&changeNanos>0&&changeNanos<1_000_000_000L&&inode>0&&
               fdPath!=null&&(fdPath.startsWith("/storage/emulated/")||fdPath.startsWith("/mnt/user/")||
                     fdPath.startsWith("/mnt/media_rw/"))&&!fdPath.endsWith(" (deleted)");
    }

    // Header-only scan capped at 1 MiB. Progressive/unknown JPEG stays on the bounded path.
    static boolean baselineJpeg(InputStream in)throws IOException{
        if(in.read()!=0xff||in.read()!=0xd8)return false;
        int remain=1024*1024-2;
        while(remain>4){
            if(in.read()!=0xff)return false;
            remain--;
            int code;
            do{code=in.read();remain--;}while(code==0xff&&remain>0);
            if(code<0||code==0||code==0xd9||code==0xda)return false;
            if(code==0xc0)return true;
            if(code>=0xc1&&code<=0xcf&&code!=0xc4&&code!=0xc8&&code!=0xcc)return false;
            if(code==1||code>=0xd0&&code<=0xd7)continue;
            int hi=in.read(),lo=in.read();
            if(lo<0||hi<0)return false;
            int length=(hi<<8)|lo;
            if(length<2||length>remain)return false;
            long left=length-2;
            while(left>0){long skipped=in.skip(left);if(skipped>0){left-=skipped;continue;}if(in.read()<0)return false;left--;}
            remain-=length;
        }
        return false;
    }
    static String safeLabel(String label){
        if(label==null||label.trim().isEmpty())return "图像";
        String clean=label.replaceAll("[\\p{Cntrl}\\p{Cf}]"," ").trim();
        if(clean.isEmpty())return "图像";
        return clean.substring(0,Math.min(140,clean.length()));
    }
}
