#include <tiffio.h>
#include <array>
#include <cassert>
#include <cstdint>
#include <string>

constexpr int T=64;
std::array<uint8_t,3> pixel(int x,int y) {return {uint8_t(x),uint8_t(y+31),uint8_t(x+y)};}
void write(TIFF* t,int w,int h,bool tiled,int ori=ORIENTATION_TOPLEFT,bool reduced=false,bool sub=false) {
    assert(TIFFSetField(t,TIFFTAG_IMAGEWIDTH,w)&&TIFFSetField(t,TIFFTAG_IMAGELENGTH,h)&&
           TIFFSetField(t,TIFFTAG_BITSPERSAMPLE,8)&&TIFFSetField(t,TIFFTAG_SAMPLESPERPIXEL,3)&&
           TIFFSetField(t,TIFFTAG_PHOTOMETRIC,PHOTOMETRIC_RGB)&&
           TIFFSetField(t,TIFFTAG_PLANARCONFIG,PLANARCONFIG_CONTIG)&&
           TIFFSetField(t,TIFFTAG_ORIENTATION,ori)&&TIFFSetField(t,TIFFTAG_COMPRESSION,COMPRESSION_NONE));
    uint64_t offsets[1]{};
    if (sub) assert(TIFFSetField(t,TIFFTAG_SUBIFD,1,offsets));
    if (reduced) assert(TIFFSetField(t,TIFFTAG_SUBFILETYPE,FILETYPE_REDUCEDIMAGE));
    if(tiled) {
        assert(TIFFSetField(t,TIFFTAG_TILEWIDTH,T)&&TIFFSetField(t,TIFFTAG_TILELENGTH,T));
        std::array<std::array<uint8_t,3>,T*T> tile;
        for(int y=0;y<h;y+=T)for(int x=0;x<w;x+=T) {
            for(int j=0;j<T;++j)for(int i=0;i<T;++i) tile[j*T+i]=pixel(x+i,y+j);
            assert(TIFFWriteTile(t,tile.data(),x,y,0,0)>0);
        }
    } else {
        assert(TIFFSetField(t,TIFFTAG_ROWSPERSTRIP,1)&&w==777);
        std::array<std::array<uint8_t,3>,777> row;
        for(int y=0;y<h;++y) {
            for(int x=0;x<w;++x) row[x]=pixel(x,y);
            assert(TIFFWriteScanline(t,row.data(),y,0)>0);
        }
    }
    assert(TIFFWriteDirectory(t));
}
int main(int argc, char** argv) {
    assert(argc==2);
    std::string dir=argv[1];
    TIFF* t=TIFFOpen((dir+"/pyramid").c_str(),"w8");assert(t);
    write(t,777,513,true,1,false,true);
    write(t,195,129,true,1,true);
    TIFFClose(t);
    t=TIFFOpen((dir+"/rotated").c_str(),"w");assert(t);
    write(t,777,513,true,6);
    TIFFClose(t);
    t=TIFFOpen((dir+"/strips").c_str(),"w8");assert(t);
    write(t,777,513,false);
    TIFFClose(t);
}
