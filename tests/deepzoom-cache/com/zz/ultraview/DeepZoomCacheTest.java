package com.zz.ultraview;

import android.content.ContentResolver;
import android.net.Uri;
import android.system.Os;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;

public final class DeepZoomCacheTest {
    private static void check(boolean test,String name){if(!test)throw new AssertionError(name);}
    private static final DeepZoomCache.Job JOB=new DeepZoomCache.Job(){
        public boolean cancelled(){return false;}
        public void status(String phase,int percent){}
        public void preview(File png,int w,int h){check(png.isFile()&&png.length()>0,"preview handed off atomically");}
    };
    private static final Uri LOCAL=new Uri("content://com.android.externalstorage.documents/document/primary%3Apicture.tif");
    private static final Uri OPAQUE=new Uri("content://other.provider/document/picture.tif");

    private static void restart(String mode,Path work)throws Exception{
        File source=work.resolve("source.tif").toFile();
        File root=work.resolve(mode.startsWith("force")?"force-cache":"cache").toFile();
        ContentResolver provider=new ContentResolver(source);
        switch(mode){
            case "seed" -> {
                try(RandomAccessFile f=new RandomAccessFile(source,"rw")){f.setLength(8L<<20);}
                check(!DeepZoomCache.open(provider,LOCAL,root,JOB).reused,"seed expected build");
            }
            case "warm" -> {
                long t=System.nanoTime();
                check(DeepZoomCache.open(provider,LOCAL,root,JOB).reused&&VipsBridge.builds==0,"new JVM cache miss");
                check(Os.bytesRead<=320L<<10,"new JVM exceeded probe budget");
                System.out.printf(java.util.Locale.ROOT,"Fresh JVM trusted cache hit: %,d bytes, %.3f ms (host/test doubles only).%n",
                                  Os.bytesRead,(System.nanoTime()-t)/1e6);
            }
            case "force-die" -> {
                provider.opaque=true;VipsBridge.normalizationRequired=true;VipsBridge.hardKill=true;
                DeepZoomCache.open(provider,OPAQUE,root,JOB);
                throw new AssertionError("hard process termination was not exercised");
            }
            case "force-recover" -> {
                provider.opaque=true;VipsBridge.normalizationRequired=true;
                check(!DeepZoomCache.list(root,JOB).get(0).complete,"interrupted JVM exposed incomplete cache");
                check(DeepZoomCache.open(provider,OPAQUE,root,JOB).resumed&&ScanlineSource.opens==0,
                      "fresh JVM did not reuse the normalized stage");
                System.out.println("Fresh JVM after abrupt halt: incomplete DZI not published; normalization checkpoint reused.");
            }
            default -> throw new IllegalArgumentException(mode);
        }
    }

    public static void main(String[] args)throws Exception{
        if(args.length==2){restart(args[0],Path.of(args[1]));return;}
        Path temp=Files.createTempDirectory("ultraview-cache-check-");
        try{
            File root=temp.resolve("local").toFile();
            File source=temp.resolve("source.tif").toFile();
            try(RandomAccessFile f=new RandomAccessFile(source,"rw")){f.setLength(8L<<20);}
            ContentResolver provider=new ContentResolver(source);
            DeepZoomCache.Result first=DeepZoomCache.open(provider,LOCAL,root,JOB);
            check(!first.reused&&!first.resumed,"unexpected initial reuse");
            int builds=VipsBridge.builds;
            Os.bytesRead=0;
            File entry=new File(first.dir,"entry.properties");
            FileTime sentinel=FileTime.fromMillis(1234000);
            Files.setLastModifiedTime(entry.toPath(),sentinel);
            DeepZoomCache.Result again=DeepZoomCache.open(provider,LOCAL,root,JOB);
            check(again.reused&&again.dir.equals(first.dir)&&VipsBridge.builds==builds,"reference fast hit was not reused");
            check(Os.bytesRead>0&&Os.bytesRead<=320L<<10,"warm cache exceeded probe read budget");
            System.out.println("trusted 8MiB document: warm open read "+Os.bytesRead+" source bytes; no build.");

            check(sentinel.equals(Files.getLastModifiedTime(entry.toPath())),"warm hit rewrote recent metadata");
            var meta=CacheMetadata.read(entry);
            meta.setProperty("lastUsed","1");
            CacheMetadata.write(entry,meta);
            check(DeepZoomCache.open(provider,LOCAL,root,JOB).reused,"stale timestamp blocked reuse");
            check(CacheMetadata.number(CacheMetadata.read(entry),"lastUsed",0)>1,"old timestamp not refreshed");
            FileTime stamp=Files.getLastModifiedTime(source.toPath());
            try(RandomAccessFile f=new RandomAccessFile(source,"rw")){f.seek(765321);f.write(15);}
            Files.setLastModifiedTime(source.toPath(),stamp);
            var changed=DeepZoomCache.open(provider,LOCAL,root,JOB);
            check(!changed.reused&&!changed.dir.equals(first.dir)&&first.dir.isDirectory(),
                "same-size same-mtime content replacement was not safely invalidated");
            Os.bytesRead=0;
            var foreign=DeepZoomCache.open(provider,OPAQUE,root,JOB);
            check(foreign.reused&&Os.bytesRead>=source.length(),"untrusted provider must rehash full data");
            System.out.println("same-size restored-mtime mutation invalidated; unknown provider read "+Os.bytesRead+" bytes.");

            File stageRoot=temp.resolve("checkpoint").toFile();
            provider.opaque=true;
            VipsBridge.normalizationRequired=true;
            VipsBridge.failOnce=true;
            try{DeepZoomCache.open(provider,OPAQUE,stageRoot,JOB);throw new AssertionError("interrupted build succeeded");}
            catch(IOException expected){check(expected.getMessage().contains("artificial"),"unexpected failure");}
            var status=DeepZoomCache.list(stageRoot,JOB);
            check(status.size()==1&&!status.get(0).complete,"partial pyramid published");
            check(ScanlineSource.opens==1,"did not create normalization checkpoint");
            Os.bytesRead=0;
            var recovered=DeepZoomCache.open(provider,OPAQUE,stageRoot,JOB);
            check(recovered.resumed&&!recovered.reused,"normalization/source was not resumed");
            check(ScanlineSource.opens==1&&Os.bytesRead==source.length(),"normalized data or completed original copy redone");
            check(DeepZoomCache.list(stageRoot,JOB).size()==1,"staging not promoted");
            System.out.println("interruption: kept completed source copy and normalization; no partial ready; retry read only identity pass, regenerated pyramid.");

            File capped=temp.resolve("capped").toFile();
            VipsBridge.normalizationRequired=false;
            DeepZoomCache.setByteLimit(capped,1);
            try{DeepZoomCache.open(provider,OPAQUE,capped,JOB);throw new AssertionError("cap ignored");}
            catch(IOException expected){check(expected.getMessage().contains("上限"),"unexpected cap failure");}
            check(!DeepZoomCache.list(capped,JOB).get(0).complete,"cap published over-limit cache");
            DeepZoomCache.setByteLimit(capped,0);
            builds=VipsBridge.builds;
            var promoted=DeepZoomCache.open(provider,OPAQUE,capped,JOB);
            check(promoted.resumed&&builds==VipsBridge.builds,"completed pyramid checkpoint rebuilt");
            DeepZoomCache.delete(root,first.dir.getName(),JOB);
            check(!first.dir.exists()&&changed.dir.exists(),"per-entry delete did not isolate target");
            DeepZoomCache.clear(root,JOB);
            check(DeepZoomCache.list(root,JOB).isEmpty(),"all-clear retained entries");
            check(CacheIdentity.baselineJpeg(new ByteArrayInputStream(new byte[]{
                (byte)255,(byte)216,(byte)255,(byte)224,0,4,1,2,(byte)255,(byte)192,0,17
            })),"baseline marker");
            check(!CacheIdentity.baselineJpeg(new ByteArrayInputStream(new byte[]{
                (byte)255,(byte)216,(byte)255,(byte)194,0,17
            })),"progressive accepted as baseline");
            System.out.println("PASS: persistence, bounded warm identity, mutation, checkpoints, cap, atomic readiness, delete, clear, JPEG probe.");
        }finally{
            try(var files=Files.walk(temp)){for(Path f:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(f);}
        }
    }
}
