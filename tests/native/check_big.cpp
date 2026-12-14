// Linux host regression: real uncompressed BigTIFF with physical allocation,
// independent analytic pixel oracle and mock AndroidBitmap, never whole-image RAM.
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fcntl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>
#include "reader.cpp"

constexpr uint32_t tile=256, width=33024, height=32768;
constexpr uint64_t Big=1ULL<<32;
constexpr uint64_t fixtureBytes=uint64_t(width)*height*4;
using clock_type=std::chrono::steady_clock;
static double ms(clock_type::time_point a){return std::chrono::duration<double,std::milli>(clock_type::now()-a).count();}
static void check(bool ok,const char* why){ if(!ok){std::fprintf(stderr,"FAIL: %s\n",why);std::exit(1);} }
static uint32_t oracle(uint32_t x,uint32_t y){
 return ((x*13u+y*3u+(x>>8)) & 255u) |
        (((x*5u+y*19u+(y>>8)) & 255u)<<8) |
        (((x^(y*7u)^((x>>9)+(y>>9))) & 255u)<<16) | 0xff000000u;
}
static void make(const char* path){
 struct statvfs fs{};
 check(statvfs(".", &fs)==0 && uint64_t(fs.f_bavail)*fs.f_frsize > fixtureBytes+512*1024*1024,"need at least 4.6 GiB of scratch space");
 TIFF* t=TIFFOpen(path,"w8"); check(t!=nullptr,"open new BigTIFF");
 uint16_t extra=EXTRASAMPLE_UNASSALPHA;
 check(TIFFSetField(t,TIFFTAG_IMAGEWIDTH,width)&&TIFFSetField(t,TIFFTAG_IMAGELENGTH,height)
  &&TIFFSetField(t,TIFFTAG_BITSPERSAMPLE,8)&&TIFFSetField(t,TIFFTAG_SAMPLESPERPIXEL,4)
  &&TIFFSetField(t,TIFFTAG_PHOTOMETRIC,PHOTOMETRIC_RGB)
  &&TIFFSetField(t,TIFFTAG_PLANARCONFIG,PLANARCONFIG_CONTIG)
  &&TIFFSetField(t,TIFFTAG_COMPRESSION,COMPRESSION_NONE)
  &&TIFFSetField(t,TIFFTAG_ORIENTATION,ORIENTATION_TOPLEFT)
  &&TIFFSetField(t,TIFFTAG_EXTRASAMPLES,1,&extra)
  &&TIFFSetField(t,TIFFTAG_TILEWIDTH,tile)&&TIFFSetField(t,TIFFTAG_TILELENGTH,tile),"write directory");
 std::vector<uint8_t> buf(tile*tile*4);
 for(uint32_t y=0;y<height;y+=tile)for(uint32_t x=0;x<width;x+=tile){
  for(uint32_t j=0;j<tile;++j)for(uint32_t i=0;i<tile;++i){
   uint32_t v=oracle(x+i,y+j);
   for(unsigned c=0;c<4;++c)buf[((size_t(j)*tile+i)*4)+c]=uint8_t(v>>(8*c));
  }
  check(TIFFWriteTile(t,buf.data(),x,y,0,0)==tmsize_t(buf.size()),"write real tile bytes");
 }
 check(TIFFWriteDirectory(t)!=0,"write first directory");
 TIFFClose(t);
}
static void verifyRegion(JNIEnv& env,jlong handle,uint32_t x,uint32_t y,uint32_t w,uint32_t h,uint32_t s,const char* label){
 const uint32_t ow=(w+s-1)/s, oh=(h+s-1)/s, stride=ow*4+16;
 TestBitmap b{{ow,oh,stride,ANDROID_BITMAP_FORMAT_RGBA_8888,0},std::vector<uint8_t>(size_t(oh)*stride,0x52)};
 auto start=clock_type::now();
 auto err=Java_com_zz_ultraview_TiffSource_nativeRead(&env,nullptr,handle,x,y,w,h,s,&b);
 const double measured=ms(start);
 check(err==nullptr,err?err:"decode");
 uint64_t hash=14695981039346656037ULL;
 for(uint32_t j=0;j<oh;++j){
  for(uint32_t i=0;i<ow;++i){
   uint32_t want=oracle(x+std::min(w-1,i*s+s/2),y+std::min(h-1,j*s+s/2));
   for(unsigned c=0;c<4;++c){
    uint8_t v=b.bytes[size_t(j)*stride+i*4+c];
    check(v==uint8_t(want>>(8*c)),"pixel mismatch");
    hash^=v;
    hash*=1099511628211ULL;
   }
  }
  for(uint32_t i=ow*4;i<stride;++i)check(b.bytes[size_t(j)*stride+i]==0x52,"row padding overwritten");
 }
 std::printf("%s: x=%u y=%u %ux%u sample=%u, %ux%u exact RGBA, FNV1a64=%016llx decode_ms=%.3f\n",
  label,x,y,w,h,s,ow,oh,(unsigned long long)hash,measured);
}
static void makePyramid(const char* path){
 TIFF* t=TIFFOpen(path,"w8");check(t!=nullptr,"open new pyramid");
 uint64_t slot=0;
 for(int level=0;level<2;++level){
  const bool sub=level!=0;
  const uint32_t w=sub?256:512,h=sub?192:384;
  check(TIFFSetField(t,TIFFTAG_IMAGEWIDTH,w)&&TIFFSetField(t,TIFFTAG_IMAGELENGTH,h)
   &&TIFFSetField(t,TIFFTAG_BITSPERSAMPLE,8)&&TIFFSetField(t,TIFFTAG_SAMPLESPERPIXEL,3)
   &&TIFFSetField(t,TIFFTAG_PHOTOMETRIC,PHOTOMETRIC_RGB)
   &&TIFFSetField(t,TIFFTAG_PLANARCONFIG,PLANARCONFIG_CONTIG)
   &&TIFFSetField(t,TIFFTAG_COMPRESSION,COMPRESSION_ADOBE_DEFLATE)
   &&TIFFSetField(t,TIFFTAG_ORIENTATION,ORIENTATION_TOPLEFT)
   &&TIFFSetField(t,TIFFTAG_TILEWIDTH,64)&&TIFFSetField(t,TIFFTAG_TILELENGTH,64),"pyramid tags");
  if(sub)check(TIFFSetField(t,TIFFTAG_SUBFILETYPE,FILETYPE_REDUCEDIMAGE),"mark reduced level");
  else check(TIFFSetField(t,TIFFTAG_SUBIFD,1,&slot),"reserve SubIFD");
  std::vector<uint8_t> pixels(64*64*3);
  for(uint32_t y=0;y<h;y+=64)for(uint32_t x=0;x<w;x+=64){
   for(uint32_t j=0;j<64;++j)for(uint32_t i=0;i<64;++i){
    uint32_t v=oracle(x+i,y+j)^(sub?0x00fefefe:0);
    for(unsigned c=0;c<3;++c)pixels[(size_t(j)*64+i)*3+c]=uint8_t(v>>(8*c));
   }
   check(TIFFWriteTile(t,pixels.data(),x,y,0,0)>0,"write pyramid tile");
  }
  check(TIFFWriteDirectory(t)!=0,"write pyramid directory");
 }
 TIFFClose(t);
}
static void verifyPyramid(JNIEnv& env){
 const char* path="subifd-pyramid.tif";makePyramid(path);
 int fd=open(path,O_RDONLY);check(fd>=0,"open pyramid fd");
 jlong h=Java_com_zz_ultraview_TiffSource_nativeOpen(&env,nullptr,fd);close(fd);
 check(h!=0,"native pyramid open");
 for(uint32_t sample:{1u,2u}){
  const uint32_t x=30,y=52,w=170,hg=138,ow=(w+sample-1)/sample,oh=(hg+sample-1)/sample;
  TestBitmap out{{ow,oh,ow*4,ANDROID_BITMAP_FORMAT_RGBA_8888,0},std::vector<uint8_t>(size_t(ow)*oh*4)};
  auto err=Java_com_zz_ultraview_TiffSource_nativeRead(&env,nullptr,h,x,y,w,hg,sample,&out);
  check(err==nullptr,err?err:"pyramid decode");
  for(uint32_t j=0;j<oh;++j)for(uint32_t i=0;i<ow;++i){
   uint32_t want=oracle((x+i*sample+sample/2)/sample,(y+j*sample+sample/2)/sample);
   if(sample==2)want^=0x00fefefe;
   for(unsigned c=0;c<4;++c)check(out.bytes[(size_t(j)*ow+i)*4+c]==uint8_t(want>>(8*c)),"incorrect native pyramid level or coordinate");
  }
 }
 Java_com_zz_ultraview_TiffSource_nativeClose(&env,nullptr,h);
 check(unlink(path)==0,"remove pyramid test fixture");
 std::puts("SubIFD 2-level BigTIFF: exact native pixels from correct level at 1x and 2x");
}
int main(){
 const char* path="allocated-4g-plus.tif";
 auto begun=clock_type::now();make(path);
 int fd=open(path,O_RDONLY);check(fd>=0,"open fixture fd");
 struct stat st{};check(fstat(fd,&st)==0&&uint64_t(st.st_size)>Big&&uint64_t(st.st_blocks)*512>=fixtureBytes,"fixture must be genuinely allocated and >4 GiB");
 // New files may still have dirty, cached pages; sync first. The advice is
 // best-effort and does not establish a system-wide cold-cache condition.
 check(fsync(fd)==0,"fsync fixture");
 auto made=ms(begun);
 TIFF* probe=TIFFOpen(path,"rm");check(probe&&TIFFIsBigTIFF(probe),"expected BigTIFF container");
 uint64_t* offsets=nullptr;
 check(TIFFGetField(probe,TIFFTAG_TILEOFFSETS,&offsets)&&offsets,"read LONG8 tile offsets");
 const auto index=TIFFComputeTile(probe,width-tile,height-tile,0,0);
 uint64_t last=offsets[index];check(last>Big&&last+tile*tile*4<=uint64_t(st.st_size),"last decoded tile must physically lie after 4 GiB");
 TIFFClose(probe);
 int advice=posix_fadvise(fd,0,0,POSIX_FADV_DONTNEED);
 JNIEnv env;auto now=clock_type::now();
 const auto h=Java_com_zz_ultraview_TiffSource_nativeOpen(&env,nullptr,fd);
 double openMs=ms(now);close(fd);check(h!=0,"native fixture open");
 check(Java_com_zz_ultraview_TiffSource_nativeSize(&env,nullptr,h)==((jlong(width)<<32)|height),"reported dimensions");
 std::printf("fixture=%ux%u logical_pixels=%llu file_bytes=%llu allocated_bytes=%llu last_tile_offset=%llu generation_and_sync_ms=%.3f advice_result=%d native_open_ms=%.3f\n",
  width,height,(unsigned long long)(uint64_t(width)*height),(unsigned long long)st.st_size,
  (unsigned long long)(uint64_t(st.st_blocks)*512),(unsigned long long)last,made,advice,openMs);
 verifyRegion(env,h,width-51,height-43,51,43,1,"tail first read (one tile above 4 GiB)");
 verifyRegion(env,h,width-51,height-43,51,43,1,"tail warm repeat");
 verifyRegion(env,h,width-384,height-369,384,369,1,"cross-tile full-resolution edge");
 verifyRegion(env,h,width-510,height-507,510,507,2,"cross-tile edge sampled 2x");
 verifyRegion(env,h,0,0,120,99,1,"head");
 Java_com_zz_ultraview_TiffSource_nativeClose(&env,nullptr,h);
 verifyPyramid(env);
 struct rusage r{};check(getrusage(RUSAGE_SELF,&r)==0,"read peak RSS");
 std::printf("peak_process_rss_kib=%ld (Linux host; includes fixture generation)\n",r.ru_maxrss);
 check(unlink(path)==0,"remove fixture");
}
