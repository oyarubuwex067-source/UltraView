package com.zz.ultraview;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;

/** Private persistent cache. Only a fully completed, atomically published pyramid is reusable. */
final class DeepZoomCache {
    // Only coalesce advisory timestamps. Identity and checkpoint writes stay synchronous.
    private static final long ACCESS_WINDOW_MS=60_000;
    private static final long RESERVE=96L<<20;
    private static final long INDEPENDENT_PREVIEW_BYTES=48L<<20;
    private static final int BUFFER=1<<20;
    private static final String FALLBACK="UV_NEEDS_BOUNDED_CODEC:";
    // Kept byte-for-byte to allow importing verified content-addressed 0.3.0 caches.
    private static final String SCHEMA="dz-png256-overlap1-v1";
    private static final String STAGE=".stage-", INCOMING=".incoming-", INDEX=".index";
    private static final Pattern KEY=Pattern.compile("[0-9a-f]{64}");

    interface Job {
        boolean cancelled();
        void status(String phase,int percent);
        /** Optional. The worker can read the preview here; its directory may be renamed later. */
        default void preview(File png,int sourceWidth,int sourceHeight){}
        /** Return true to take ownership of the immediate TIFF viewer. */
        default boolean region(RegionPyramid source){return false;}
    }
    static final class Result {
        final File dir;
        final int width,height,maxLevel;
        final boolean reused,resumed;
        Result(File dir,int w,int h,boolean reused){this(dir,w,h,reused,false);}
        Result(File dir,int w,int h,boolean reused,boolean resumed){
            this.dir=dir; width=w; height=h; this.reused=reused; this.resumed=resumed;
            maxLevel=32-Integer.numberOfLeadingZeros(Math.max(w,h)-1);
        }
    }
    static final class Entry {
        final String key,label;
        final long bytes,lastUsedMillis;
        final int width,height;
        final boolean complete;
        Entry(String key,String label,long bytes,int width,int height,long lastUsedMillis,boolean complete){
            this.key=key; this.label=label; this.bytes=bytes; this.width=width; this.height=height;
            this.lastUsedMillis=lastUsedMillis; this.complete=complete;
        }
    }
    private static final class DocumentInfo {
        long size=-1,modified=-1;
        String label="图像";
        boolean document;
    }
    private static final class FileIdentity {
        final String version,probes;
        FileIdentity(String version,String probes){this.version=version;this.probes=probes;}
    }
    private static final class Fingerprint {
        final String key;
        final long size;
        Fingerprint(String key,long size){this.key=key;this.size=size;}
    }

    private DeepZoomCache(){}
    static void check(Job job)throws InterruptedIOException {
        if(job.cancelled()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");
    }

    // All directory reads/writes, including management, serialize with builds in this process.
    // MainActivity also serializes them with view/export/share access to the active entry.
    static synchronized Result open(ContentResolver resolver,Uri uri,File root,Job job)throws IOException{
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("无法创建本地图块目录");
        cleanInterruptedMetadata(root,job);
        final DocumentInfo info=info(resolver,uri);
        final File alias=new File(new File(root,INDEX),CacheIdentity.textKey(uri.normalizeScheme().toString()));
        job.status("正在读取文件", -1);
        ParcelFileDescriptor original=resolver.openFileDescriptor(uri,"r");
        if(original==null)throw new IOException("文件无法读取");
        try(ParcelFileDescriptor fd=original){
            StructStat initial=stat(fd);
            String descriptorPath="/proc/self/fd/"+fd.getFd();
            boolean seekable=canSeek(fd), regular=OsConstants.S_ISREG(initial.st_mode);
            boolean direct=seekable&&canReopen(descriptorPath);
            FileIdentity trusted=direct?trusted(uri,info,fd,initial,job):null;
            Properties prior=CacheMetadata.read(alias);
            if(trusted!=null&&match(prior,trusted)){
                String key=prior.getProperty("key","");
                if(KEY.matcher(key).matches()){
                    Result cached=hit(root,key,info.label);
                    if(cached!=null){ensureSame(fd,initial,-1);job.status("已恢复原图块缓存",100);return cached;}
                }
            }

            // A supported embedded pyramid can show its first tile before a new
            // source SHA-256 scan. No views or metadata from it are published to
            // the durable cache until the separate content verification succeeds.
            boolean earlyRegion=direct&&offerRegion(descriptorPath,job);
            File incoming=seekable?null:new File(root,INCOMING+UUID.randomUUID());
            try {
                job.status(trusted==null?"正在完整校验文件":"正在验证新版本图像",0);
                Fingerprint file=readFingerprint(fd,seekable,incoming,initial.st_size,job,
                        trusted==null?"正在完整校验文件":"正在验证新版本图像");
                if(seekable)ensureSame(fd,initial,regular?file.size:-1);
                if(trusted!=null)verifyTrustedVersion(resolver,uri,info,fd,initial,trusted,job);
                Result cached=hit(root,file.key,info.label);
                if(cached!=null){
                    remember(alias,trusted,file.key);
                    job.status("已恢复原图块缓存",100);
                    return cached;
                }
                return buildOrResume(resolver,uri,root,job,info,alias,fd,initial,seekable,direct,descriptorPath,
                        incoming,file,trusted,earlyRegion);
            }finally{if(incoming!=null)incoming.delete();}
        }
    }

    private static Result buildOrResume(ContentResolver resolver,Uri uri,File root,Job job,DocumentInfo info,
           File alias,ParcelFileDescriptor fd,StructStat initial,boolean seekable,boolean direct,
           String descriptorPath,File incoming,Fingerprint file,FileIdentity trusted,boolean earlyRegion)throws IOException{
        File stage=new File(root,STAGE+file.key);
        if(!stage.isDirectory()&&!stage.mkdir())throw new IOException("无法创建图块工作目录");
        Properties entry=CacheMetadata.read(new File(stage,"entry.properties"));
        entry.setProperty("label",info.label);
        entry.setProperty("lastUsed",Long.toString(System.currentTimeMillis()));
        CacheMetadata.write(new File(stage,"entry.properties"),entry);
        long limit=byteLimit(root);
        long committed=limit==0?0:completedBytes(root,job);
        if(limit>0&&committed>=limit)throw new IOException("图块缓存已达到你设置的上限，请在缓存管理中释放空间或调整上限");

        File stagedSource=new File(stage,"source.bin");
        File copied=new File(stage,"source.done");
        File normal=new File(stage,"normalized.png");
        File normalDone=new File(stage,"normalized.done");
        File built=new File(stage,"pyramid.done");
        Result ready=null;
        boolean resumed=false;
        if(file.key.equals(CacheMetadata.read(built).getProperty("key"))){
            try{ready=descriptor(stage,false,true);resumed=true;}
            catch(IOException e){remove(built);}
        }

        if(ready==null){
            remove(new File(stage,"image.dzi"));
            remove(new File(stage,"image_files"));
            remove(new File(stage,".normalize"));
            String sourcePath=descriptorPath;
            if(!direct){
                Properties receipt=CacheMetadata.read(copied);
                boolean saved=valid(stagedSource,receipt,"bytes",file.size);
                if(!saved){
                    remove(stagedSource);
                    remove(copied);
                    if(incoming!=null)CacheMetadata.rename(incoming,stagedSource);
                    else{
                        job.status("正在暂存原图",0);
                        // Copy and hash together so a descriptor whose provider mutates it cannot
                        // be cached under the old fingerprint.
                        File part=new File(stage,"source.part");
                        Fingerprint copy=readFingerprint(fd,true,part,file.size,job,"正在暂存原图");
                        if(!file.key.equals(copy.key))throw new IOException("暂存时源文件发生变化，请重新打开");
                        CacheMetadata.rename(part,stagedSource);
                    }
                    saveSize(copied,stagedSource,0);
                }else resumed=true;
                sourcePath=stagedSource.getPath();
            }

            Properties receipt=CacheMetadata.read(normalDone);
            long orientation=CacheMetadata.number(receipt,"orientation",0);
            boolean normalized=orientation>=1&&orientation<=8&&valid(normal,receipt,"bytes",-1);
            if(!normalized){remove(normalDone);remove(normal);}
            if(stage.getUsableSpace()<RESERVE)throw new IOException("手机剩余空间不足，已保留可续用的缓存");
            boolean immediate=earlyRegion||(!direct&&offerRegion(sourcePath,job));
            long dimensions=dimensions(sourcePath);
            if(!immediate)preview(stage,sourcePath,dimensions,file.size,job);
            if(dimensions!=0){
                entry.setProperty("width",Integer.toString((int)(dimensions>>>32)));
                entry.setProperty("height",Integer.toString((int)dimensions));
                CacheMetadata.write(new File(stage,"entry.properties"),entry);
            }
            if(resumed||normalized)job.status("已续用完成的暂存数据，正在生成图块",0);
            String error;
            if(normalized){
                resumed=true;
                error=build(normal.getPath(),stage,job,(int)orientation);
            }else{
                error=build(sourcePath,stage,job,0);
                if(error!=null&&error.startsWith(FALLBACK)){
                    try{orientation=Integer.parseInt(error.substring(FALLBACK.length()));}
                    catch(NumberFormatException e){throw new IOException("图像方向无效",e);}
                    if(orientation<1||orientation>8)throw new IOException("图像方向无效");
                    remove(new File(stage,"image.dzi"));remove(new File(stage,"image_files"));
                    File part=new File(stage,"normalized.part");
                    File temporary=new File(stage,".normalize");
                    if(!temporary.mkdir())throw new IOException("无法创建交错图像暂存目录");
                    try(ParcelFileDescriptor input=direct?ParcelFileDescriptor.dup(fd.getFileDescriptor()):
                                       ParcelFileDescriptor.open(stagedSource,ParcelFileDescriptor.MODE_READ_ONLY)){
                        normalize(input,temporary,part,job);
                    }finally{remove(temporary);}
                    if(direct&&trusted==null)verifyFull(fd,initial,file,job);
                    if(direct&&trusted!=null)verifyTrustedVersion(resolver,uri,info,fd,initial,trusted,job);
                    CacheMetadata.rename(part,normal);
                    saveSize(normalDone,normal,(int)orientation);
                    error=build(normal.getPath(),stage,job,(int)orientation);
                }
            }
            if(error!=null)throw new IOException(error);
            if(direct&&trusted==null)verifyFull(fd,initial,file,job);
            if(direct&&trusted!=null)verifyTrustedVersion(resolver,uri,info,fd,initial,trusted,job);
            ready=descriptor(stage,false,resumed);
            // Creation of this marker occurs only after libvips returned success and the
            // exact source was validated. A mid-dzsave tree is never a verified checkpoint.
            Properties completion=new Properties();completion.setProperty("key",file.key);
            CacheMetadata.write(built,completion);
        }

        remove(stagedSource);remove(copied);remove(normal);remove(normalDone);
        remove(new File(stage,"source.part"));remove(new File(stage,"normalized.part"));
        remove(new File(stage,"preview.part.png"));
        long bytes=size(stage,job);
        if(limit>0&&(bytes>limit||committed>limit-bytes))
            throw new IOException("新图块超出你设置的缓存上限，已保留本次工作；请清理缓存或提高上限");
        entry.setProperty("bytes",Long.toString(bytes));
        entry.setProperty("width",Integer.toString(ready.width));
        entry.setProperty("height",Integer.toString(ready.height));
        CacheMetadata.write(new File(stage,"entry.properties"),entry);
        // Marker and directory are only published on successful completion, never on cancel.
        check(job);
        Properties published=new Properties();published.setProperty("key",file.key);
        CacheMetadata.write(new File(stage,"ready"),published);
        File finalDir=new File(root,file.key);
        if(finalDir.exists())remove(finalDir); // Only a verified-corrupt previous result can be left here.
        CacheMetadata.rename(stage,finalDir);
        remember(alias,trusted,file.key);
        return new Result(finalDir,ready.width,ready.height,false,resumed);
    }

    private static Result hit(File root,String key,String label)throws IOException{
        File dir=new File(root,key);
        File marker=new File(dir,"ready");
        if(!dir.isDirectory()||Files.isSymbolicLink(dir.toPath())||!marker.isFile())return null;
        // Version 0.3.0 used a synced byte marker; any new marker must match its directory hash.
        try{
            if(marker.length()==1){
                try(FileInputStream in=new FileInputStream(marker)){
                    if(in.read()!=1)return null;
                }
            }else if(!key.equals(CacheMetadata.read(marker).getProperty("key")))return null;
            Result result=descriptor(dir,true,false);
            recordAccess(result,label);
            return result;
        }catch(IOException invalid){return null;}
    }

    private static void recordAccess(Result result,String label){
        File entry=new File(result.dir,"entry.properties");
        Properties metadata=CacheMetadata.read(entry);
        long now=System.currentTimeMillis();
        long last=CacheMetadata.number(metadata,"lastUsed",0);
        if(last>0 && last<=now && now-last<ACCESS_WINDOW_MS &&
                label.equals(metadata.getProperty("label")) &&
                result.width==CacheMetadata.number(metadata,"width",-1) &&
                result.height==CacheMetadata.number(metadata,"height",-1))return;
        metadata.setProperty("label",label);
        metadata.setProperty("lastUsed",Long.toString(now));
        metadata.setProperty("width",Integer.toString(result.width));
        metadata.setProperty("height",Integer.toString(result.height));
        try{CacheMetadata.write(entry,metadata);}catch(IOException ignored){}
    }

    private static void saveSize(File receipt,File data,int orientation)throws IOException{
        Properties p=new Properties();
        p.setProperty("bytes",Long.toString(data.length()));
        p.setProperty("orientation",Integer.toString(orientation));
        CacheMetadata.write(receipt,p);
    }
    private static boolean valid(File data,Properties p,String field,long expected){
        long n=CacheMetadata.number(p,field,-1);
        return n>0&&(expected<0||n==expected)&&data.isFile()&&!Files.isSymbolicLink(data.toPath())&&data.length()==n;
    }
    private static boolean match(Properties index,FileIdentity id){
        return id.version.equals(index.getProperty("version"))&&id.probes.equals(index.getProperty("probe"));
    }
    private static void remember(File alias,FileIdentity id,String key){
        if(id==null){alias.delete();return;}
        Properties p=new Properties();p.setProperty("version",id.version);
        p.setProperty("probe",id.probes);p.setProperty("key",key);
        try{CacheMetadata.write(alias,p);}catch(IOException ignored){}
    }
    private static void verifyFull(ParcelFileDescriptor fd,StructStat before,Fingerprint expected,Job job)throws IOException{
        ensureSame(fd,before,-1);
        Fingerprint after=readFingerprint(fd,true,null,expected.size,job,"正在验证源文件未发生变化");
        if(!expected.key.equals(after.key)||expected.size!=after.size)throw new IOException("处理期间源文件发生变化，请重新打开");
        ensureSame(fd,before,-1);
    }
    private static void verifyTrustedVersion(ContentResolver resolver,Uri uri,DocumentInfo original,ParcelFileDescriptor fd,
                               StructStat before,FileIdentity trusted,Job job)throws IOException{
        ensureSame(fd,before,-1);
        DocumentInfo after=info(resolver,uri);
        if(original.modified!=after.modified||original.size!=after.size)throw new IOException("处理期间源文件版本发生变化，请重新打开");
        FileIdentity now=trusted(uri,after,fd,stat(fd),job);
        if(now==null||!now.probes.equals(trusted.probes)||!now.version.equals(trusted.version))
            throw new IOException("处理期间源文件版本发生变化，请重新打开");
    }
    private static DocumentInfo info(ContentResolver resolver,Uri uri){
        DocumentInfo d=new DocumentInfo();
        // The platform local external-storage provider is separately established by authority,
        // standard DocumentsContract document identifier, and a real local fd.
        if("content".equals(uri.getScheme())&&"com.android.externalstorage.documents".equals(uri.getAuthority())){
            try{d.document=DocumentsContract.getDocumentId(uri)!=null&&uri.getPathSegments().contains("document");}
            catch(RuntimeException ignored){}
        }
        String[] names={OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        try(Cursor c=resolver.query(uri,names,null,null,null)){
            if(c!=null&&c.moveToFirst()){
                int a=c.getColumnIndex(names[0]);int b=c.getColumnIndex(names[1]);int e=c.getColumnIndex(names[2]);
                if(a>=0&&!c.isNull(a))d.label=CacheIdentity.safeLabel(c.getString(a));
                if(b>=0&&!c.isNull(b))d.size=c.getLong(b);
                if(e>=0&&!c.isNull(e))d.modified=c.getLong(e);
            }
        }catch(RuntimeException ignored){}
        return d;
    }
    private static FileIdentity trusted(Uri uri,DocumentInfo info,ParcelFileDescriptor fd,
                            StructStat st,Job job)throws IOException{
        String link;
        try{link=Os.readlink("/proc/self/fd/"+fd.getFd());}
        catch(ErrnoException e){return null;}
        if(!CacheIdentity.trustedVersion(uri.getAuthority(),link,OsConstants.S_ISREG(st.st_mode),
                info.document,st.st_size,info.size,info.modified,st.st_ctime,st.st_ctim.tv_nsec,st.st_ino))return null;
        String version=info.modified+":"+st.st_size+":"+st.st_dev+":"+st.st_ino+":"+
                st.st_mtim.tv_sec+":"+st.st_mtim.tv_nsec+":"+st.st_ctim.tv_sec+":"+st.st_ctim.tv_nsec;
        String probes=CacheIdentity.probe(st.st_size,(bytes,off,n,pos)->pread(fd,bytes,off,n,pos),()->check(job));
        return new FileIdentity(version,probes);
    }
    private static Fingerprint readFingerprint(ParcelFileDescriptor fd,boolean seekable,File copy,long expected,Job job,
                                     String phase)throws IOException{
        MessageDigest digest=CacheIdentity.digest();
        digest.update(SCHEMA.getBytes(StandardCharsets.US_ASCII));
        try(FileOutputStream out=copy==null?null:new FileOutputStream(copy)){
            byte[] bytes=new byte[BUFFER];long pos=0;int last=-1;
            while(true){
                check(job);
                int n=seekable?pread(fd,bytes,0,bytes.length,pos):readSequential(fd,bytes);
                if(n<=0)break;
                if(out!=null){
                    if(copy.getUsableSpace()<RESERVE+n)throw new IOException("手机剩余空间不足，无法暂存源文件");
                    out.write(bytes,0,n);
                }
                digest.update(bytes,0,n);pos+=n;
                int pc=percent(pos,expected);
                if(pc/5!=last){last=pc/5;job.status(phase,pc);}
            }
            if(pos<1)throw new IOException("空图像文件");
            if(out!=null)out.getFD().sync();
            return new Fingerprint(CacheIdentity.hex(digest.digest()),pos);
        }
    }
    private static boolean canSeek(ParcelFileDescriptor fd){
        try{Os.lseek(fd.getFileDescriptor(),0,OsConstants.SEEK_CUR);return true;}
        catch(ErrnoException e){return false;}
    }
    private static boolean canReopen(String path){
        try(FileInputStream candidate=new FileInputStream(path)){return candidate.read()>=0;}
        catch(IOException e){return false;}
    }
    private static int pread(ParcelFileDescriptor fd,byte[] data,int offset,int n,long position)throws IOException{
        try{return Os.pread(fd.getFileDescriptor(),data,offset,n,position);}
        catch(ErrnoException|InterruptedIOException e){throw new IOException("无法读取源图像",e);}
    }
    private static int readSequential(ParcelFileDescriptor fd,byte[] data)throws IOException{
        try{return Os.read(fd.getFileDescriptor(),data,0,data.length);}
        catch(ErrnoException|InterruptedIOException e){throw new IOException("无法读取源图像",e);}
    }
    private static StructStat stat(ParcelFileDescriptor fd)throws IOException{
        try{return Os.fstat(fd.getFileDescriptor());}
        catch(ErrnoException e){throw new IOException("无法读取图像文件状态",e);}
    }
    private static void ensureSame(ParcelFileDescriptor fd,StructStat a,long observed)throws IOException{
        StructStat b=stat(fd);
        if(a.st_size!=b.st_size||a.st_ino!=b.st_ino||a.st_dev!=b.st_dev||
           a.st_mtim.tv_sec!=b.st_mtim.tv_sec||a.st_mtim.tv_nsec!=b.st_mtim.tv_nsec||
           a.st_ctim.tv_sec!=b.st_ctim.tv_sec||a.st_ctim.tv_nsec!=b.st_ctim.tv_nsec||
           (observed>=0&&a.st_size!=observed))
            throw new IOException("读取期间源文件发生变化，请重新打开");
    }

    private static boolean offerRegion(String path,Job job)throws IOException{
        check(job);
        RegionPyramid source=null;
        boolean accepted=false;
        try{
            source=RegionPyramid.open(path);
            if(source==null||source.minLevel>8)return false;
            for(int level=source.minLevel;level<=source.maxLevel;level++)
                if(!source.supportsLevel(level))return false;
            accepted=job.region(source);
            return accepted;
        }catch(LinkageError|RuntimeException unavailable){
            return false;
        }finally{if(source!=null&&!accepted)try{source.close();}catch(LinkageError|RuntimeException ignored){}}
    }
    private static long dimensions(String path){
        try{return VipsBridge.nativeDimensions(path);}
        catch(UnsatisfiedLinkError unavailable){return 0;}
    }
    private static void preview(File stage,String source,long dimensions,long bytes,Job job)throws IOException{
        if(dimensions==0)return;
        int w=(int)(dimensions>>>32),h=(int)dimensions;
        if(w<1||h<1)return;
        File preview=new File(stage,"preview.png");
        if(preview.isFile()&&preview.length()>0){
            job.preview(preview,w,h);
            return;
        }
        // This independent preview may otherwise cause a second complete decode for giant
        // non-pyramidal PNG/TIFF. Their main asynchronous build is not held up by a preview.
        if(bytes>INDEPENDENT_PREVIEW_BYTES||w*(long)h>100_000_000){
            // JPEG's filename thumbnail uses integer shrink-on-load. Require a baseline SOF;
            // nativePreview still independently refuses multiscan/unsafe codecs.
            try(FileInputStream header=new FileInputStream(source)){
                if(!CacheIdentity.baselineJpeg(header))return;
            }catch(IOException e){return;}
        }
        check(job);
        File part=new File(stage,"preview.part.png");
        job.status("正在读取低清预览",0);
        String error=VipsBridge.nativePreview(source,part.getPath(),new VipsBridge.Token(){
            @Override public boolean isCancelled(){return job.cancelled()||stage.getUsableSpace()<RESERVE;}
            @Override public void progress(int p){job.status("正在读取低清预览",p);}
        });
        check(job);
        if(error==null&&part.isFile()&&part.length()>0){
            try(FileOutputStream sync=new FileOutputStream(part,true)){sync.getFD().sync();}
            CacheMetadata.rename(part,preview);
            job.preview(preview,w,h);
        }else part.delete();
    }
    private static String build(String source,File stage,Job job,int orientation)throws IOException{
        final boolean[] lowDisk={false};
        final int[] reported={-1};
        job.status("正在建立 Deep Zoom 图块",0);
        String error=VipsBridge.nativeBuild(source,new File(stage,"image").getPath(),new VipsBridge.Token(){
            public boolean isCancelled(){
                if(stage.getUsableSpace()<RESERVE)lowDisk[0]=true;
                return job.cancelled()||lowDisk[0];
            }
            public void progress(int pc){if(pc!=reported[0]){reported[0]=pc;job.status("正在建立 Deep Zoom 图块",pc);}}
        },orientation);
        check(job);
        if(lowDisk[0])throw new IOException("手机剩余空间不足，已保留可续用的暂存数据");
        return error;
    }
    private static void normalize(ParcelFileDescriptor source,File directory,File png,Job job)throws IOException{
        final int[] last={-1};
        job.status("正在用磁盘解码交错图像",0);
        try(ScanlineSource in=ScanlineSource.open(ParcelFileDescriptor.dup(source.getFileDescriptor()),directory,
            (done,total)->{
                int pc=percent(done,total);
                if(pc!=last[0]){last[0]=pc;job.status("正在用磁盘解码交错图像",pc);}
                return !job.cancelled()&&directory.getUsableSpace()>=RESERVE;
            });
            FileOutputStream out=new FileOutputStream(png)){
            last[0]=-1;
            ImageExporter.writePng(in,0,0,in.width(),in.height(),in.width(),in.height(),out,(done,total)->{
                int pc=percent(done,total);
                if(pc!=last[0]){last[0]=pc;job.status("正在暂存无损显示数据",pc);}
                return !job.cancelled()&&directory.getUsableSpace()>=RESERVE;
            });
            out.getFD().sync();
        }catch(IOException e){
            check(job);
            if(directory.getUsableSpace()<RESERVE)throw new IOException("手机空间不足，无法处理交错图像",e);
            throw e;
        }
    }

    static synchronized List<Entry> list(File root,Job job)throws IOException{
        List<Entry> entries=new ArrayList<>();
        File[] list=root.listFiles((p,n)->KEY.matcher(n).matches()||n.startsWith(STAGE)&&KEY.matcher(n.substring(STAGE.length())).matches());
        if(list==null)return entries;
        for(File f:list){
            check(job);
            boolean completed=KEY.matcher(f.getName()).matches();
            String key=completed?f.getName():f.getName().substring(STAGE.length());
            boolean ready=completed&&new File(f,"ready").isFile();
            Properties p=CacheMetadata.read(new File(f,"entry.properties"));
            int w=(int)CacheMetadata.number(p,"width",0),h=(int)CacheMetadata.number(p,"height",0);
            if(ready&&(w<1||h<1)){
                try{Result d=descriptor(f,true,false);w=d.width;h=d.height;}
                catch(IOException corrupt){ready=false;}
            }
            long bytes=ready?CacheMetadata.number(p,"bytes",-1):-1;
            if(bytes<0)bytes=size(f,job);
            // Key is the actual safe entry name; incomplete staging gets an unambiguous separate key.
            entries.add(new Entry(completed?key:STAGE+key,CacheIdentity.safeLabel(p.getProperty("label")),
                      bytes,w,h,CacheMetadata.number(p,"lastUsed",f.lastModified()),ready));
        }
        entries.sort(Comparator.comparingLong((Entry e)->e.lastUsedMillis).reversed());
        return entries;
    }
    static synchronized void delete(File root,String key,Job job)throws IOException{
        if(key==null||!(KEY.matcher(key).matches()||key.startsWith(STAGE)&&KEY.matcher(key.substring(STAGE.length())).matches()))
            throw new IOException("无效的图块缓存条目");
        check(job);
        remove(new File(root,key));
        if(KEY.matcher(key).matches()){
            File[] indices=new File(root,INDEX).listFiles();
            if(indices!=null)for(File idx:indices)if(key.equals(CacheMetadata.read(idx).getProperty("key")))idx.delete();
        }
    }
    static synchronized void clear(File root,Job job)throws IOException{
        File[] list=root.listFiles((p,n)->KEY.matcher(n).matches()||n.startsWith(STAGE)||
               n.startsWith(INCOMING)||n.equals(INDEX)||n.startsWith(".staging-"));
        if(list!=null)for(File f:list){check(job);remove(f);}
    }
    static synchronized long byteLimit(File root){return Math.max(0,CacheMetadata.number(CacheMetadata.read(new File(root,"policy.properties")),"limit",0));}
    static synchronized void setByteLimit(File root,long bytes)throws IOException{
        if(bytes<0)throw new IllegalArgumentException("Cache limit cannot be negative");
        Properties p=new Properties();p.setProperty("limit",Long.toString(bytes));
        CacheMetadata.write(new File(root,"policy.properties"),p);
    }
    private static long completedBytes(File root,Job job)throws IOException{
        long all=0;
        File[] entries=root.listFiles((p,n)->KEY.matcher(n).matches());
        if(entries!=null)for(File e:entries)if(new File(e,"ready").isFile()){
            check(job);
            long used=CacheMetadata.number(CacheMetadata.read(new File(e,"entry.properties")),"bytes",-1);
            if(used<0)used=size(e,job);
            all=Long.MAX_VALUE-all<used?Long.MAX_VALUE:all+used;
        }
        return all;
    }
    private static void cleanInterruptedMetadata(File root,Job job)throws IOException{
        File[] files=root.listFiles((p,n)->n.startsWith(INCOMING)||n.startsWith(".staging-")||n.startsWith(".meta-"));
        if(files!=null)for(File f:files){check(job);remove(f);}
    }
    private static Result descriptor(File dir,boolean reused,boolean resumed)throws IOException{
        File xml=new File(dir,"image.dzi");
        long size=xml.length();
        if(size<=0||size>4096||Files.isSymbolicLink(xml.toPath()))throw new IOException("Deep Zoom 描述文件无效");
        String text=new String(Files.readAllBytes(xml.toPath()),StandardCharsets.UTF_8);
        int w=number(text,"Width"),h=number(text,"Height");
        if(number(text,"TileSize")!=256||number(text,"Overlap")!=1||!text.contains("Format=\"png\""))
            throw new IOException("Deep Zoom 图块参数不匹配");
        Result result=new Result(dir,w,h,reused,resumed);
        File tiles=new File(dir,"image_files");
        if(!nonEmpty(tiles,"0/0_0.png")||!nonEmpty(tiles,result.maxLevel+"/0_0.png")||
           !nonEmpty(tiles,result.maxLevel+"/"+((w-1)/256)+"_"+((h-1)/256)+".png"))
            throw new IOException("Deep Zoom 图块不完整");
        return result;
    }
    private static boolean nonEmpty(File parent,String path){
        File f=new File(parent,path); return f.isFile()&&f.length()>0&&!Files.isSymbolicLink(f.toPath());
    }
    private static int number(String xml,String name)throws IOException{
        java.util.regex.Matcher m=Pattern.compile("\\b"+name+"=\"([0-9]+)\"").matcher(xml);
        try{if(m.find()){int n=Integer.parseInt(m.group(1));if(n>0)return n;}}catch(NumberFormatException ignored){}
        throw new IOException("无效的 Deep Zoom 参数 "+name);
    }
    private static int percent(long done,long total){return total<=0?-1:(int)Math.min(100,100.0*done/total);}
    private static long size(File p,Job job)throws IOException{
        check(job);
        // One no-follow stat per tile instead of three separate filesystem queries.
        BasicFileAttributes attributes=Files.readAttributes(p.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(attributes.isSymbolicLink())return 0;
        if(!attributes.isDirectory())return attributes.size();
        long n=0;File[] list=p.listFiles();
        if(list==null)throw new IOException("无法读取本地缓存");
        for(File f:list){long x=size(f,job);n=Long.MAX_VALUE-x<n?Long.MAX_VALUE:n+x;}
        return n;
    }
    private static void remove(File p)throws IOException{
        if(!Files.isSymbolicLink(p.toPath())&&p.isDirectory()){
            File[] list=p.listFiles();
            if(list==null)throw new IOException("无法读取缓存目录");
            for(File f:list)remove(f);
        }
        if(!p.delete()&&(p.exists()||Files.isSymbolicLink(p.toPath())))throw new IOException("无法删除不完整或旧缓存");
    }
}
