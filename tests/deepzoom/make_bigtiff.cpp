// Standalone non-sparse giant fixture generator for the libvips-host suite.
#include <tiffio.h>
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>
#include <vector>

constexpr uint32_t side=256, w=33024, h=32768;
constexpr uint64_t data_bytes=uint64_t(w)*h*4;
static void need(bool ok,const char* what) { if(!ok){std::fprintf(stderr,"fixture: %s\n",what);std::exit(1);} }
static std::array<uint8_t,4> rgba(uint32_t x,uint32_t y) {
 return {uint8_t((x/16+3*(y/64))%256),uint8_t((y/32+5*(x/64))%256),
         uint8_t(((x/16)^(y/16))%256),uint8_t(128+(x/64+y/64)%128)};
}
int main(int argc,char** argv) {
 need(argc==2,"supply an output path");
 struct statvfs fs{};
 need(statvfs(".",&fs)==0&&uint64_t(fs.f_bavail)*fs.f_frsize>data_bytes+(768<<20),"at least 4.8 GiB free scratch required");
 TIFF* t=TIFFOpen(argv[1],"w8");need(t,"open output BigTIFF");
 uint16_t unassociated=EXTRASAMPLE_UNASSALPHA;
 need(TIFFSetField(t,TIFFTAG_IMAGEWIDTH,w)&&TIFFSetField(t,TIFFTAG_IMAGELENGTH,h)
  &&TIFFSetField(t,TIFFTAG_BITSPERSAMPLE,8)&&TIFFSetField(t,TIFFTAG_SAMPLESPERPIXEL,4)
  &&TIFFSetField(t,TIFFTAG_PHOTOMETRIC,PHOTOMETRIC_RGB)
  &&TIFFSetField(t,TIFFTAG_EXTRASAMPLES,1,&unassociated)
  &&TIFFSetField(t,TIFFTAG_PLANARCONFIG,PLANARCONFIG_CONTIG)
  &&TIFFSetField(t,TIFFTAG_COMPRESSION,COMPRESSION_NONE)
  &&TIFFSetField(t,TIFFTAG_ORIENTATION,ORIENTATION_TOPLEFT)
  &&TIFFSetField(t,TIFFTAG_TILEWIDTH,side)&&TIFFSetField(t,TIFFTAG_TILELENGTH,side),"write metadata");
 std::vector<std::array<uint8_t,4>> tile(side*side);
 for(uint32_t y=0;y<h;y+=side)for(uint32_t x=0;x<w;x+=side) {
  for(uint32_t j=0;j<side;++j)for(uint32_t i=0;i<side;i+=16) {
   auto pixel=rgba(x+i,y+j);
   for(uint32_t f=0;f<16;++f)tile[size_t(j)*side+i+f]=pixel;
  }
  need(TIFFWriteTile(t,tile.data(),x,y,0,0)==tmsize_t(side*side*4),"write an allocated tile");
 }
 need(TIFFWriteDirectory(t)!=0,"write directory");TIFFClose(t);
 int fd=open(argv[1],O_RDONLY);need(fd>=0&&fsync(fd)==0,"flush fixture");
 struct stat st{};need(fstat(fd,&st)==0&&uint64_t(st.st_size)>(1ULL<<32)&&uint64_t(st.st_blocks)*512>=data_bytes,"verify physical allocation");close(fd);
 t=TIFFOpen(argv[1],"rm");need(t&&TIFFIsBigTIFF(t),"verify BigTIFF");
 uint64_t* offsets=nullptr;
 need(TIFFGetField(t,TIFFTAG_TILEOFFSETS,&offsets)&&offsets,"get offsets");
 uint64_t offset=offsets[TIFFComputeTile(t,w-1,h-1,0,0)];
 need(offset>(1ULL<<32)&&offset+side*side*4<=uint64_t(st.st_size),"last tile physically stored above 4 GiB");
 TIFFClose(t);
 std::printf("{\"bytes\":%llu,\"physical_bytes\":%llu,\"last_tile_offset\":%llu,\"width\":%u,\"height\":%u}\n",
  (unsigned long long)st.st_size,(unsigned long long)(uint64_t(st.st_blocks)*512),(unsigned long long)offset,w,h);
}
