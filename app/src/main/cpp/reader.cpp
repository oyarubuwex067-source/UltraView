#include <jni.h>
#include <android/bitmap.h>
#include <tiffio.h>
#include <unistd.h>
#include <sys/stat.h>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <vector>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <memory>
struct Level { uint64_t offset; uint32_t w,h; };
static_assert(sizeof(off_t) >= 8, "UltraView requires 64-bit file offsets");
struct Reader {
 int fd=-1;
 uint64_t pos=0, length=0;
 TIFF* t=nullptr;
 std::vector<Level> levels;
 ~Reader(){if(t)TIFFClose(t); if(fd>=0)close(fd);}
};
static tmsize_t readAt(thandle_t handle, void* buffer, tmsize_t count) {
 auto* r=static_cast<Reader*>(handle);
 if (count<0 || r->pos>r->length) return -1;
 uint64_t wanted=std::min<uint64_t>(static_cast<uint64_t>(count),r->length-r->pos);
 size_t done=0;
 auto* bytes=static_cast<uint8_t*>(buffer);
 while(done<wanted) {
  size_t n=static_cast<size_t>(std::min<uint64_t>(wanted-done,16*1024*1024));
  ssize_t got=pread(r->fd,bytes+done,n,static_cast<off_t>(r->pos));
  if(got<0 && errno==EINTR) continue;
  if(got<0) return -1;
  if(got==0) break;
  done+=static_cast<size_t>(got);
  r->pos+=static_cast<uint64_t>(got);
 }
 return static_cast<tmsize_t>(done);
}
static tmsize_t rejectWrite(thandle_t,void*,tmsize_t) {return -1;}
static int keepFd(thandle_t) {return 0;}
static toff_t fileSize(thandle_t handle) {return static_cast<Reader*>(handle)->length;}
static toff_t seekTo(thandle_t handle,toff_t offset,int whence) {
 auto* r=static_cast<Reader*>(handle);
 uint64_t base=0;
 if(whence==SEEK_SET) {
  if(offset>r->length) return static_cast<toff_t>(-1);
  r->pos=offset; return r->pos;
 }
 if(whence==SEEK_CUR) base=r->pos;
 else if(whence==SEEK_END) base=r->length;
 else return static_cast<toff_t>(-1);
 uint64_t next;
 if(offset>uint64_t(INT64_MAX)) {
  const uint64_t magnitude=~static_cast<uint64_t>(offset)+1;
  if(magnitude>base) return static_cast<toff_t>(-1);
  next=base-magnitude;
 } else {
  if(offset>r->length-base) return static_cast<toff_t>(-1);
  next=base+offset;
 }
 r->pos=next;
 return static_cast<toff_t>(next);
}
static Reader* reader(jlong p){return reinterpret_cast<Reader*>(p);}
static jstring error(JNIEnv* e,const char* s){return e->NewStringUTF(s);}
static bool dims(TIFF* t,uint32_t& w,uint32_t& h){return TIFFGetField(t,TIFFTAG_IMAGEWIDTH,&w)&&TIFFGetField(t,TIFFTAG_IMAGELENGTH,&h)&&w&&h;}
static void addLevel(Reader* r){uint32_t w=0,h=0;if(!dims(r->t,w,h))return; auto b=r->levels[0];
 if(w>=b.w||h>=b.h||std::abs(double(w)/b.w-double(h)/b.h)>0.015)return;
 auto off=TIFFCurrentDirOffset(r->t); for(auto l:r->levels)if(l.offset==off)return;
 r->levels.push_back({off,w,h});}
extern "C" JNIEXPORT jlong JNICALL Java_com_zz_ultraview_TiffSource_nativeOpen(JNIEnv*,jclass,jint fd){
 try {
 auto r=std::make_unique<Reader>();
 r->fd=dup(fd);
 struct stat st{};
 if(r->fd<0||fstat(r->fd,&st)!=0||st.st_size<=0)return 0;
 r->length=static_cast<uint64_t>(st.st_size);
 auto* opts=TIFFOpenOptionsAlloc();if(!opts)return 0;
 // Single allocation safety guard, not an image-wide pixel or file size cap.
 TIFFOpenOptionsSetMaxSingleMemAlloc(opts,64*1024*1024);
 TIFF* t=TIFFClientOpenExt("local.tiff","rDmc",r.get(),readAt,rejectWrite,
                         seekTo,keepFd,fileSize,nullptr,nullptr,opts);
 TIFFOpenOptionsFree(opts);
 if(!t)return 0;
 r->t=t;
 uint32_t w=0,h=0;if(!dims(t,w,h)||w>INT32_MAX||h>INT32_MAX)return 0;
 r->levels.push_back({TIFFCurrentDirOffset(t),w,h});
 uint16_t n=0; uint64_t* off=nullptr;std::vector<uint64_t> subs;
 if(TIFFGetField(t,TIFFTAG_SUBIFD,&n,&off)&&off)subs.assign(off,off+std::min<int>(n,128));
 for(auto s:subs)if(TIFFSetSubDirectory(t,s))addLevel(r.get());
 if(TIFFSetDirectory(t,0))for(int i=0;i<128&&TIFFReadDirectory(t);++i){uint32_t flags=0;TIFFGetFieldDefaulted(t,TIFFTAG_SUBFILETYPE,&flags);if(flags&FILETYPE_REDUCEDIMAGE)addLevel(r.get());}
 if(!TIFFSetSubDirectory(t,r->levels[0].offset))return 0;
 return reinterpret_cast<jlong>(r.release());
 } catch(...) {return 0;}
}
extern "C" JNIEXPORT jlong JNICALL Java_com_zz_ultraview_TiffSource_nativeSize(JNIEnv*,jclass,jlong p){auto b=reader(p)->levels[0];return (jlong(b.w)<<32)|b.h;}
extern "C" JNIEXPORT void JNICALL Java_com_zz_ultraview_TiffSource_nativeClose(JNIEnv*,jclass,jlong p){delete reader(p);}
extern "C" JNIEXPORT jstring JNICALL Java_com_zz_ultraview_TiffSource_nativeRead(JNIEnv* e,jclass,jlong p,jint x,jint y,jint w,jint h,jint sample,jobject bitmap){
 try {
 auto* r=reader(p);
 if(!r||x<0||y<0||w<=0||h<=0||sample<=0)return error(e,"无效图块范围");
 auto base=r->levels[0], lev=base;
 if(uint64_t(x)+w>base.w||uint64_t(y)+h>base.h)return error(e,"图块超出原图边界");
 for(auto l:r->levels)if(double(base.w)/l.w<=sample*1.05 && double(base.h)/l.h<=sample*1.05 && l.w<lev.w)lev=l;
 TIFF* t=r->t;if(!TIFFSetSubDirectory(t,lev.offset))return error(e,"无法读取 TIFF 图像层");
 uint16_t orientation=1,compression=1;TIFFGetFieldDefaulted(t,TIFFTAG_ORIENTATION,&orientation);TIFFGetFieldDefaulted(t,TIFFTAG_COMPRESSION,&compression);
 if(orientation!=ORIENTATION_TOPLEFT)return error(e,"此版本仅支持左上原点 TIFF");
 if(!TIFFIsCODECConfigured(compression))return error(e,"此版本未包含此 TIFF 压缩编码");
 bool tiled=TIFFIsTiled(t);uint32_t bw=lev.w,bh=0;
 if(tiled){TIFFGetField(t,TIFFTAG_TILEWIDTH,&bw);TIFFGetField(t,TIFFTAG_TILELENGTH,&bh);}else{TIFFGetFieldDefaulted(t,TIFFTAG_ROWSPERSTRIP,&bh);bh=std::min(bh,lev.h);}
 if(!bw||!bh)return error(e,"无效的 TIFF 图块或条带尺寸");
 bool largeBlock=uint64_t(bw)*bh>8ull*1024*1024;
 AndroidBitmapInfo info{};if(AndroidBitmap_getInfo(e,bitmap,&info)!=ANDROID_BITMAP_RESULT_SUCCESS||info.format!=ANDROID_BITMAP_FORMAT_RGBA_8888)return error(e,"位图格式错误");
 uint32_t ow=info.width,oh=info.height;if(!ow||!oh||ow>512||oh>512)return error(e,"请求块超出限制");
 auto sx=[&](uint32_t i){return uint32_t(std::min<uint64_t>(lev.w-1,(uint64_t(x)+std::min<uint64_t>(w-1,uint64_t(i)*sample+sample/2))*lev.w/base.w));};
 auto sy=[&](uint32_t j){return uint32_t(std::min<uint64_t>(lev.h-1,(uint64_t(y)+std::min<uint64_t>(h-1,uint64_t(j)*sample+sample/2))*lev.h/base.h));};
 // Uncompressed 8-bit, contiguous gray and RGB strips can be addressed
 // directly, including strips whose entire decoded buffer would be too large.
 if(largeBlock && !tiled && compression==COMPRESSION_NONE) {
  uint16_t bits=0,spp=0,photo=0,planar=0,fmt=0;
  TIFFGetFieldDefaulted(t,TIFFTAG_BITSPERSAMPLE,&bits);
  TIFFGetFieldDefaulted(t,TIFFTAG_SAMPLESPERPIXEL,&spp);
  TIFFGetFieldDefaulted(t,TIFFTAG_PLANARCONFIG,&planar);
  TIFFGetFieldDefaulted(t,TIFFTAG_SAMPLEFORMAT,&fmt);
  TIFFGetField(t,TIFFTAG_PHOTOMETRIC,&photo);
  bool gray=spp==1&&(photo==PHOTOMETRIC_MINISBLACK||photo==PHOTOMETRIC_MINISWHITE);
  bool rgb=spp==3&&photo==PHOTOMETRIC_RGB;
  if(bits==8&&planar==PLANARCONFIG_CONTIG&&fmt==SAMPLEFORMAT_UINT&&(gray||rgb)) {
   std::vector<uint8_t> raster(size_t(ow)*oh*4);
   std::vector<uint8_t> block(65536);
   uint64_t rowSize=uint64_t(lev.w)*spp;
   for(uint32_t j=0;j<oh;++j){
    uint32_t yy=sy(j); uint32_t strip=TIFFComputeStrip(t,yy,0);
    uint64_t offset=TIFFGetStrileOffset(t,strip), size=TIFFGetStrileByteCount(t,strip);
    uint64_t within=uint64_t(yy%bh)*rowSize;
    if(!offset||within>size||rowSize>size-within||offset>r->length||size>r->length-offset)
     return error(e,"TIFF 条带范围无效");
    uint64_t begin=UINT64_MAX,end=0;
    for(uint32_t i=0;i<ow;++i){
     uint64_t rel=uint64_t(sx(i))*spp;
     if(rel<begin||rel+spp>end) {
      begin=rel; end=std::min<uint64_t>(rowSize,begin+block.size());
      if(seekTo(r,offset+within+begin,SEEK_SET)==static_cast<toff_t>(-1)||
          readAt(r,block.data(),end-begin)!=static_cast<tmsize_t>(end-begin))
       return error(e,"无法读取 TIFF 条带像素");
     }
     auto* dst=raster.data()+(size_t(j)*ow+i)*4;
     auto* src=block.data()+(rel-begin);
     if(gray)dst[0]=dst[1]=dst[2]=photo==PHOTOMETRIC_MINISWHITE?255-src[0]:src[0];
     else {dst[0]=src[0];dst[1]=src[1];dst[2]=src[2];}
     dst[3]=255;
    }
   }
   void* pixels=nullptr;
   if(AndroidBitmap_lockPixels(e,bitmap,&pixels)!=ANDROID_BITMAP_RESULT_SUCCESS)return error(e,"无法写入位图");
   for(uint32_t j=0;j<oh;++j)std::memcpy(static_cast<uint8_t*>(pixels)+size_t(j)*info.stride,raster.data()+size_t(j)*ow*4,size_t(ow)*4);
   AndroidBitmap_unlockPixels(e,bitmap);return nullptr;
  }
 }
 if(largeBlock)return error(e,"这个 TIFF 编码的单个块超出安全解码预算；请改为常规分块 TIFF");
 // For TIFFs with no reduced resolution layer, avoid reading tens of thousands
 // of compressed blocks for one preview tile. Coarsen the preview only, then
 // progressively use exact samples as the user zooms in.
 uint64_t nx=uint64_t(sx(ow-1)/bw-sx(0)/bw)+1,ny=uint64_t(sy(oh-1)/bh-sy(0)/bh)+1;
 uint32_t step=1;while(uint64_t(std::min<uint64_t>(nx,(ow+step-1)/step))*std::min<uint64_t>(ny,(oh+step-1)/step)>128)step*=2;
 uint32_t gw=(ow+step-1)/step,gh=(oh+step-1)/step;
 std::vector<uint32_t> raster(size_t(bw)*bh),grid(size_t(gw)*gh),xs(gw),ys(gh);
 for(uint32_t i=0;i<gw;i++)xs[i]=sx(i*step);for(uint32_t j=0;j<gh;j++)ys[j]=sy(j*step);
 for(uint32_t j=0;j<gh;){uint32_t by=ys[j]/bh*bh,jend=j+1;while(jend<gh&&ys[jend]/bh*bh==by)++jend;
  uint32_t actualH=tiled?bh:std::min(bh,lev.h-by);
  for(uint32_t i=0;i<gw;){uint32_t bx=xs[i]/bw*bw,iend=i+1;while(iend<gw&&xs[iend]/bw*bw==bx)++iend;
   int ok=tiled?TIFFReadRGBATile(t,bx,by,raster.data()):TIFFReadRGBAStrip(t,by,raster.data());if(!ok)return error(e,"TIFF 数据块解码失败");
   for(uint32_t jj=j;jj<jend;++jj)for(uint32_t ii=i;ii<iend;++ii)grid[size_t(jj)*gw+ii]=raster[size_t(actualH-1-(ys[jj]-by))*bw+xs[ii]-bx];
   i=iend;
  }j=jend;
 }
 void* pixels=nullptr;if(AndroidBitmap_lockPixels(e,bitmap,&pixels)!=ANDROID_BITMAP_RESULT_SUCCESS)return error(e,"无法写入位图");
 for(uint32_t j=0;j<oh;j++){auto* row=static_cast<uint8_t*>(pixels)+size_t(j)*info.stride;for(uint32_t i=0;i<ow;i++){auto c=grid[size_t(j/step)*gw+i/step];row[i*4]=TIFFGetR(c);row[i*4+1]=TIFFGetG(c);row[i*4+2]=TIFFGetB(c);row[i*4+3]=TIFFGetA(c);}}
 AndroidBitmap_unlockPixels(e,bitmap);return nullptr;
 }catch(...){return error(e,"原生解码内存不足或发生错误");}
}
