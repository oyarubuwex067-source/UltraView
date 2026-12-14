#include <cassert>
#include <chrono>
#include <string>
#include <sys/resource.h>
#include <sys/stat.h>
#include "scanline.cpp"

static uint8_t expected(uint32_t x,uint32_t y,int ch) {
    switch(ch) {
    case 0: return (x%16)*9;
    case 1: return (y%16)*11;
    case 2: return ((x+y)%16)*13;
    default: return (x%7==0)?101:255;
    }
}
static void makePng(const char* path,int w,int h,bool adam7,int compression=1) {
    FILE* stream=fopen(path,"wb");assert(stream);
    png_structp png=png_create_write_struct(PNG_LIBPNG_VER_STRING,nullptr,nullptr,nullptr);
    png_infop info=png_create_info_struct(png);assert(png&&info);
    assert(setjmp(png_jmpbuf(png))==0);
    png_init_io(png,stream);
    png_set_IHDR(png,info,w,h,8,PNG_COLOR_TYPE_RGBA,adam7?PNG_INTERLACE_ADAM7:PNG_INTERLACE_NONE,
        PNG_COMPRESSION_TYPE_BASE,PNG_FILTER_TYPE_BASE);
    png_set_compression_level(png,compression);png_set_filter(png,0,PNG_FILTER_NONE);
    png_write_info(png,info);
    int passes=png_set_interlace_handling(png);
    std::vector<std::vector<uint8_t>> rows(16,std::vector<uint8_t>(size_t(w)*4));
    for(int y=0;y<16;y++) for(int x=0;x<w;x++) for(int c=0;c<4;c++) rows[y][size_t(x)*4+c]=expected(x,y,c);
    for(int pass=0;pass<passes;pass++) for(int y=0;y<h;y++) png_write_row(png,rows[y%16].data());
    png_write_end(png,info);png_destroy_write_struct(&png,&info);fclose(stream);
}
static void makeJpeg(const char* path,int w,int h,bool progressive) {
    FILE* file=fopen(path,"wb");assert(file);
    jpeg_compress_struct j{};jpeg_error_mgr e{};
    Cache backing;backing.folder=".";
    Decode d{&backing,nullptr,nullptr,nullptr};
    JpegScope owner(&d);
    j.err=jpeg_std_error(&e);j.client_data=&d;
    jpeg_create_compress(&j);
    jpeg_stdio_dest(&j,file);j.image_width=w;j.image_height=h;j.input_components=3;j.in_color_space=JCS_RGB;
    jpeg_set_defaults(&j);jpeg_set_quality(&j,91,TRUE);
    if(progressive) jpeg_simple_progression(&j);
    jpeg_start_compress(&j,TRUE);
    std::vector<std::vector<uint8_t>> rows(16,std::vector<uint8_t>(size_t(w)*3));
    for(int y=0;y<16;y++) for(int x=0;x<w;x++) for(int c=0;c<3;c++) rows[y][size_t(x)*3+c]=expected(x,y,c);
    for(int y=0;y<h;y++){JSAMPROW row=rows[y%16].data();assert(jpeg_write_scanlines(&j,&row,1)==1);}
    jpeg_finish_compress(&j);jpeg_destroy_compress(&j);fclose(file);
}
static std::vector<uint8_t> jpegReference(const char* path,int x,int y,int w,int h) {
    FILE* f=fopen(path,"rb");assert(f);
    jpeg_decompress_struct j{};jpeg_error_mgr e{};
    Cache backing;backing.folder=".";
    Decode d{&backing,nullptr,nullptr,nullptr};
    JpegScope owner(&d);
    j.err=jpeg_std_error(&e);j.client_data=&d;
    jpeg_create_decompress(&j);
    jpeg_stdio_src(&j,f);assert(jpeg_read_header(&j,TRUE)==JPEG_HEADER_OK);
    j.out_color_space=JCS_EXT_RGBA;assert(jpeg_start_decompress(&j));
    std::vector<uint8_t> row(size_t(j.output_width)*4),ref(size_t(w)*h*4);
    for(int yy=0;yy<y+h;yy++){
        JSAMPROW p=row.data();
        assert(jpeg_read_scanlines(&j,&p,1)==1);
        if(yy>=y) std::memcpy(ref.data()+size_t(yy-y)*w*4,row.data()+size_t(x)*4,size_t(w)*4);
    }
    jpeg_destroy_decompress(&j);fclose(f);return ref;
}
static TestBitmap readChunk(Cache& c,int x,int y,int w,int h,int sample) {
    unsigned ow=(w+sample-1)/sample,oh=(h+sample-1)/sample,stride=ow*4+8;
    TestBitmap bitmap{{ow,oh,stride,ANDROID_BITMAP_FORMAT_RGBA_8888,0},std::vector<uint8_t>(size_t(oh)*stride,0xee)};
    JNIEnv e;
    auto err=Java_com_zz_ultraview_ScanlineSource_nativeRead(&e,nullptr,reinterpret_cast<jlong>(&c),x,y,w,h,sample,&bitmap);
    if(err) std::fprintf(stderr,"nativeRead failed: %s\n",err);
    assert(!err);
    return bitmap;
}
static void verifyPng(const char* path,int w,int h) {
    FILE* f=fopen(path,"rb");assert(f);
    Cache cache;cache.folder=".";
    Decode d{&cache,nullptr,nullptr,nullptr};
    using clock=std::chrono::steady_clock;
    auto started=clock::now();
    if(!loadPng(&d,f)){std::fprintf(stderr,"%s: %s\n",path,d.error);std::abort();}
    auto indexed=clock::now();
    fclose(f);free(d.row);free(d.lower);
    assert(cache.levels[0].w==unsigned(w) && cache.levels[0].h==unsigned(h));
    auto test=[&](int x,int y,int tw,int th,int sample) {
        auto map=readChunk(cache,x,y,tw,th,sample);
        for(unsigned j=0;j<map.info.height;++j) for(unsigned i=0;i<map.info.width;++i) {
            const auto* pixel=map.bytes.data()+size_t(j)*map.info.stride+4*i;
            const unsigned xx=x+i*sample,yy=y+j*sample;
            const unsigned alpha=expected(xx,yy,3);
            assert(pixel[3]==alpha);
            for(int ch=0;ch<3;ch++)assert(pixel[ch]==(unsigned(expected(xx,yy,ch))*alpha+127)/255);
        }
    };
    int readW=std::min(47,w),readH=std::min(41,h);
    test(w-readW,h-readH,readW,readH,1);
    test(0,0,readW,readH,4);
    auto finished=clock::now();
    auto ms=[](auto delta){return std::chrono::duration_cast<std::chrono::milliseconds>(delta).count();};
    struct rusage usage{};
    struct stat input{};
    assert(getrusage(RUSAGE_SELF,&usage)==0 && stat(path,&input)==0);
    std::printf("PASS %s %dx%d: index %lld ms; 2 verified reads %lld ms; cache %llu B, input %llu B; peak process RSS %ld KiB\n",
        path,w,h,(long long)ms(indexed-started),(long long)ms(finished-indexed),(unsigned long long)cache.length,
        (unsigned long long)input.st_size,usage.ru_maxrss);
}
static void verifyJpeg(const char* path,int w,int h,bool progressive) {
    FILE* f=fopen(path,"rb");assert(f);
    Cache cache;cache.folder=".";
    Decode d{&cache,nullptr,nullptr,nullptr};
    if(!loadJpeg(&d,f)){std::fprintf(stderr,"%s: %s\n",path,d.error);std::abort();}
    fclose(f);free(d.row);free(d.lower);
    const int tw=60,th=69,x=w-tw,y=h-th;
    auto map=readChunk(cache,x,y,tw,th,1);
    auto ref=jpegReference(path,x,y,tw,th);
    for(int j=0;j<th;j++) assert(std::memcmp(map.bytes.data()+size_t(j)*map.info.stride,ref.data()+size_t(j)*tw*4,tw*4)==0);
    if(progressive) assert(d.scratchClaim>16*1024*1024);
    std::printf("PASS %s %dx%d: exact RGBA vs direct decode; JPEG coefficient spill %llu B\n",
        path,w,h,(unsigned long long)d.scratchClaim);
}
int main() {
    if(const char* part=std::getenv("UV_SCANLINE_LARGE")) if(std::string(part)=="4gb") {
        makePng("over4GiB.png",10000,108000,false,0);
        struct stat file{};
        assert(stat("over4GiB.png",&file)==0 && uint64_t(file.st_size)>4ull*1024*1024*1024);
        verifyPng("over4GiB.png",10000,108000);
        return 0;
    }
    makePng("normal.png",113,81,false);verifyPng("normal.png",113,81);
    makePng("adam7.png",113,81,true);verifyPng("adam7.png",113,81);
    makePng("adam7-narrow.png",1,49,true);verifyPng("adam7-narrow.png",1,49);
    makeJpeg("baseline.jpg",113,81,false);verifyJpeg("baseline.jpg",113,81,false);
    makeJpeg("progressive.jpg",3568,3600,true);verifyJpeg("progressive.jpg",3568,3600,true);
    if(const char* part=std::getenv("UV_SCANLINE_LARGE")) if(std::string(part)=="1") {
        makePng("100mp.png",10000,10001,false);verifyPng("100mp.png",10000,10001);
    }
}
