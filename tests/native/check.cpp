#include <cassert>
#include <cstdio>
#include <fcntl.h>
#include <string>
#include "reader.cpp"
static uint8_t color(uint32_t x,uint32_t y,int ch){
 return ch==0 ? (x%17)+15 : ch==1 ? (y%23)+70 : (x%13)+(y%19)+110;
}
static void make(const char* path,bool big,bool tiled,uint32_t w,uint32_t h,bool wideStrip=false){
 auto* t=TIFFOpen(path,big?"w8":"w");
 assert(t);
 assert(TIFFSetField(t,TIFFTAG_IMAGEWIDTH,w)); assert(TIFFSetField(t,TIFFTAG_IMAGELENGTH,h));
 assert(TIFFSetField(t,TIFFTAG_BITSPERSAMPLE,8)); assert(TIFFSetField(t,TIFFTAG_SAMPLESPERPIXEL,3));
 assert(TIFFSetField(t,TIFFTAG_PHOTOMETRIC,PHOTOMETRIC_RGB));
 assert(TIFFSetField(t,TIFFTAG_PLANARCONFIG,PLANARCONFIG_CONTIG));
 assert(TIFFSetField(t,TIFFTAG_COMPRESSION,wideStrip ? COMPRESSION_NONE : COMPRESSION_ADOBE_DEFLATE));
 if(!wideStrip)assert(TIFFSetField(t,TIFFTAG_ZIPQUALITY,1));
 assert(TIFFSetField(t,TIFFTAG_ORIENTATION,ORIENTATION_TOPLEFT));
 if(tiled){
  const uint32_t size = w > 1000 ? 256 : 32;
  assert(TIFFSetField(t,TIFFTAG_TILEWIDTH,size)); assert(TIFFSetField(t,TIFFTAG_TILELENGTH,size));
  std::vector<uint8_t> tile(size*size*3);
  for(uint32_t y=0;y<h;y+=size) for(uint32_t x=0;x<w;x+=size){
   for(uint32_t j=0;j<size;++j)for(uint32_t i=0;i<size;++i)for(int c=0;c<3;++c)tile[(j*size+i)*3+c]=color(x+i,y+j,c);
   assert(TIFFWriteTile(t,tile.data(),x,y,0,0)>0);
  }
 } else {
  assert(TIFFSetField(t,TIFFTAG_ROWSPERSTRIP,wideStrip?h:9));
  std::vector<uint8_t> row(w*3);
  for(uint32_t y=0;y<h;++y){
   for(uint32_t x=0;x<w;++x)for(int c=0;c<3;++c)row[x*3+c]=color(x,y,c);
   assert(TIFFWriteScanline(t,row.data(),y,0)>0);
  }
 }
 TIFFClose(t);
}
static void check(const char* path,uint32_t width,uint32_t height,int x,int y,int w,int h,int s){
 int fd=open(path,O_RDONLY); assert(fd>=0); JNIEnv e;
 auto p=Java_com_zz_ultraview_TiffSource_nativeOpen(&e,nullptr,fd); close(fd); assert(p);
 assert(Java_com_zz_ultraview_TiffSource_nativeSize(&e,nullptr,p)==(jlong(width)<<32|height));
 uint32_t ow=(w+s-1)/s, oh=(h+s-1)/s, stride=ow*4+8;
 TestBitmap b{{ow,oh,stride,ANDROID_BITMAP_FORMAT_RGBA_8888,0}, std::vector<uint8_t>(oh*stride)};
 auto err=Java_com_zz_ultraview_TiffSource_nativeRead(&e,nullptr,p,x,y,w,h,s,&b);
 if(err) std::fprintf(stderr,"native error: %s\n",err);
 assert(!err);
 for(uint32_t j=0;j<oh;++j)for(uint32_t i=0;i<ow;++i){
  auto k=j*stride+i*4; uint32_t xx=x+std::min(w-1,int(i)*s+s/2), yy=y+std::min(h-1,int(j)*s+s/2);
  for(int c=0;c<3;++c)assert(b.bytes[k+c]==color(xx,yy,c));
  assert(b.bytes[k+3]==255);
 }
 Java_com_zz_ultraview_TiffSource_nativeClose(&e,nullptr,p);
}
int main(){
 for(bool big:{false,true})for(bool tiled:{false,true}){
  auto path=std::string("test-")+(big?"big":"classic")+(tiled?"-tile.tif":"-strip.tif");
  make(path.c_str(),big,tiled,113,81);
  for(int s:{1,2,4})check(path.c_str(),113,81,21,13,92,68,s);
  std::printf("PASS %s: edge tile and sampling 1x/2x/4x\n",path.c_str());
 }
 const char* path="test-300mp.tif";
 make(path,true,true,25000,12000);
 check(path,25000,12000,24616,11616,384,384,1);
 std::puts("PASS BigTIFF 300 MP: exact RGBA at bottom-right edge");
 const char* strip="test-wide-strip.tif";
 make(strip,true,false,5000,2200,true);
 check(strip,5000,2200,4571,1910,429,290,1);
 check(strip,5000,2200,4571,1910,429,290,4);
 std::puts("PASS one 11 MP uncompressed strip: bounded exact ROI, 1x and 4x");
}
