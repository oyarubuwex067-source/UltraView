#include <jni.h>
#include <android/bitmap.h>
#include <fcntl.h>
#include <sys/statvfs.h>
#include <unistd.h>
#include <cerrno>
#include <climits>
#include <csetjmp>
#include <cstdint>
#include <cstddef>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <limits>
#include <new>
#include <vector>

extern "C" {
#include <jpeglib.h>
#include <jerror.h>
#include <jmemsys.h>
#include <png.h>
}

namespace {
static_assert(sizeof(off_t) >= 8 && sizeof(long) >= 8,
              "UltraView requires a 64-bit Android ABI and 64-bit file offsets.");
constexpr uint64_t kMaxOffset=uint64_t(std::numeric_limits<off_t>::max());
constexpr uint64_t kMinFree=64ull*1024*1024;

struct Level { uint32_t w,h; uint64_t offset; };
struct Cache {
    int fd = -1;
    Level levels[32]{};
    unsigned n = 0;
    uint64_t length = 0;
    const char* folder = nullptr;
    ~Cache(){ if(fd>=0) close(fd); }
};

struct Decode {
    Cache* cache;
    JNIEnv* env;
    jobject progress;
    jmethodID method;
    char error[256]{};
    uint8_t* row = nullptr;
    uint8_t* lower = nullptr;
    uint64_t scratchClaim = 0;
    uint64_t pngMemory = 0;
    bool cancelled = false;
};

void explain(Decode* d,const char* error) {
    if(d->error[0]==0) std::snprintf(d->error,sizeof(d->error),"%s",error);
}

bool report(Decode* d,uint64_t done,uint64_t total) {
    if(d->cancelled) return false;
    if(d->progress && (done==0 || done==total || done%64==0)) {
        bool keep=d->env->CallBooleanMethod(d->progress,d->method,jlong(done),jlong(total));
        if(!keep || d->env->ExceptionCheck()) {
            d->cancelled=true;
            explain(d,"图像索引已取消");
            return false;
        }
    }
    return true;
}

int anonymousFile(const char* path) {
    char name[PATH_MAX];
    int chars=std::snprintf(name,sizeof(name),"%s/ultraview-XXXXXX",path);
    if(chars<0 || size_t(chars)>=sizeof(name)) return -1;
    int fd=mkstemp(name);
    if(fd>=0) {
        if(unlink(name)!=0) { close(fd); return -1; }
        if(fcntl(fd,F_SETFD,FD_CLOEXEC)<0) { close(fd);return -1; }
    }
    return fd;
}

bool transfer(int fd,void* out,size_t bytes,uint64_t offset,bool writeMode) {
    if(offset>kMaxOffset || uint64_t(bytes)>kMaxOffset-offset) return false;
    auto* p=static_cast<uint8_t*>(out);
    while(bytes) {
        const size_t take=std::min<size_t>(bytes,1024*1024*64);
        const ssize_t n=writeMode ? pwrite(fd,p,take,off_t(offset)) : pread(fd,p,take,off_t(offset));
        if(n<0 && errno==EINTR) continue;
        if(n<=0) return false;
        p+=n; offset+=uint64_t(n); bytes-=size_t(n);
    }
    return true;
}

bool budget(Decode* d,uint64_t amount) {
    struct statvfs fs{};
    if(statvfs(d->cache->folder,&fs)!=0 || fs.f_frsize==0) {
        explain(d,"无法检查图块缓存的剩余磁盘空间");return false;
    }
    const uint64_t free=uint64_t(fs.f_bavail)>kMaxOffset/fs.f_frsize ?
        kMaxOffset : uint64_t(fs.f_bavail)*fs.f_frsize;
    if(free<kMinFree || amount>free-kMinFree) {
        explain(d,"可用存储空间不足，无法创建无损分块缓存");return false;
    }
    return true;
}

bool plan(Decode* d,uint32_t width,uint32_t height) {
    auto* c=d->cache;
    if(!width || !height || width>INT_MAX || height>INT_MAX) {
        explain(d,"图片尺寸超出当前安卓坐标类型");return false;
    }
    for(;;) {
        const uint64_t pixels=uint64_t(width)*height;
        if(pixels>kMaxOffset/4 || c->length>kMaxOffset-pixels*4 ||
                c->n>=sizeof(c->levels)/sizeof(c->levels[0])) {
            explain(d,"图片缓存大小超出 64 位文件偏移");return false;
        }
        c->levels[c->n++]={width,height,c->length};
        c->length+=pixels*4;
        if(width<=1&&height<=1) break;
        width=(width+1)/2; height=(height+1)/2;
    }
    if(!budget(d,c->length)) return false;
    c->fd=anonymousFile(c->folder);
    if(c->fd<0 || ftruncate(c->fd,off_t(c->length))!=0) {
        explain(d,"无法建立图块缓存");return false;
    }
    d->row=static_cast<uint8_t*>(malloc(size_t(c->levels[0].w)*4));
    d->lower=static_cast<uint8_t*>(malloc(size_t(c->levels[0].w/2+1)*4));
    if(!d->row||!d->lower) { explain(d,"没有足够内存解码一行像素");return false; }
    return true;
}

bool saveLevels(Decode* d,uint32_t y) {
    auto* c=d->cache;
    // A dyadic pyramid with top-left nearest sampling. Level zero is unchanged.
    // Keep one shrinking row in place. Only every 2^k-th source row is emitted.
    for(unsigned lev=1;lev<c->n && (y&((uint64_t(1)<<lev)-1))==0;++lev) {
        const auto lvl=c->levels[lev];
        auto* from=lev==1 ? d->row : d->lower;
        for(uint32_t x=0;x<lvl.w;++x) {
            uint8_t pixel[4];
            std::memcpy(pixel,from+size_t(x)*8,4);
            std::memcpy(d->lower+size_t(x)*4,pixel,4);
        }
        if(!transfer(c->fd,d->lower,size_t(lvl.w)*4,lvl.offset+
               uint64_t(y>>lev)*lvl.w*4,true)) {
            explain(d,"写入缩放层缓存失败");return false;
        }
    }
    return true;
}

bool saveRow(Decode* d,uint32_t y,bool finalPass) {
    auto* c=d->cache;
    const auto base=c->levels[0];
    if(!transfer(c->fd,d->row,size_t(base.w)*4,uint64_t(y)*base.w*4,true)) {
        explain(d,"写入图块缓存失败，可能是设备空间不足");return false;
    }
    return !finalPass || saveLevels(d,y);
}

thread_local Decode* activeJpeg=nullptr;
struct JpegScope {
    Decode* previous;
    explicit JpegScope(Decode* d):previous(activeJpeg) {activeJpeg=d;}
    ~JpegScope(){activeJpeg=previous;}
};

struct JpegError {
    jpeg_error_mgr base;
    jmp_buf jump;
};
void jpegFail(j_common_ptr info) {
    auto* d=static_cast<Decode*>(info->client_data);
    char msg[JMSG_LENGTH_MAX];
    (*info->err->format_message)(info,msg);
    if(d) explain(d,msg);
    longjmp(reinterpret_cast<JpegError*>(info->err)->jump,1);
}
void jpegEmit(j_common_ptr info,int level) {
    if(level<0) jpegFail(info); // Truncation/corruption must not silently fill tiles.
}
void jpegProgress(j_common_ptr info) {
    auto* d=static_cast<Decode*>(info->client_data);
    if(!d || !d->progress) return;
    const auto* p=info->progress;
    if(p && p->pass_limit>0 && p->total_passes>0 &&
       !report(d,uint64_t(p->completed_passes)*uint64_t(p->pass_limit)+uint64_t(p->pass_counter),
          uint64_t(p->total_passes)*uint64_t(p->pass_limit))) {
        ERREXIT(info,JERR_FILE_READ);
    }
}

bool loadJpeg(Decode* d,FILE* source) {
    JpegScope owner(d);
    // Heap-owned structs remain valid after a codec longjmp.
    auto* j=static_cast<jpeg_decompress_struct*>(calloc(1,sizeof(jpeg_decompress_struct)));
    auto* e=static_cast<JpegError*>(calloc(1,sizeof(JpegError)));
    if(!j||!e){free(j);free(e);explain(d,"JPEG 解码器内存不足");return false;}
    jpeg_progress_mgr progress{};
    j->err=jpeg_std_error(&e->base);
    j->err->error_exit=jpegFail;
    j->err->emit_message=jpegEmit;
    j->client_data=d;
    bool ok=false;
    if(setjmp(e->jump)==0) {
        jpeg_create_decompress(j);
        progress.progress_monitor=jpegProgress;
        j->progress=&progress;
        jpeg_stdio_src(j,source);
        if(jpeg_read_header(j,TRUE)==JPEG_HEADER_OK) {
            const bool cmyk=j->jpeg_color_space==JCS_CMYK || j->jpeg_color_space==JCS_YCCK;
            j->out_color_space=cmyk?JCS_CMYK:JCS_EXT_RGBA;
            jpeg_calc_output_dimensions(j);
            if(plan(d,j->output_width,j->output_height) && report(d,0,j->output_height) &&
                    jpeg_start_decompress(j)) {
                ok=true;
                while(j->output_scanline<j->output_height) {
                    const uint32_t y=j->output_scanline;
                    JSAMPROW row=d->row;
                    if(jpeg_read_scanlines(j,&row,1)!=1) { ok=false; break; }
                    if(cmyk) {
                        for(uint32_t x=0;x<j->output_width;++x) {
                            auto* px=d->row+size_t(x)*4;
                            const unsigned k=px[3];
                            for(int i=0;i<3;++i) {
                                const unsigned c=px[i];
                                px[i]=j->saw_Adobe_marker ? (c*k+127)/255 :
                                      ((255-c)*(255-k)+127)/255;
                            }
                            px[3]=255;
                        }
                    }
                    if(!saveRow(d,y,true) || !report(d,y+1,j->output_height)) {ok=false;break;}
                }
                if(ok) ok=jpeg_finish_decompress(j)==TRUE;
            }
        }
    } else {
        ok=false;
    }
    jpeg_destroy_decompress(j);
    free(j);free(e);
    return ok;
}

void pngFail(png_structp p,png_const_charp msg) {
    auto* d=static_cast<Decode*>(png_get_error_ptr(p));
    if(d) explain(d,msg);
    png_longjmp(p,1);
}
void pngWarn(png_structp,png_const_charp) {}
struct alignas(std::max_align_t) PngBlock { size_t size; };
png_voidp pngAlloc(png_structp p,png_alloc_size_t n) {
    auto* d=static_cast<Decode*>(png_get_mem_ptr(p));
    constexpr uint64_t kWorkingMemory=96ull*1024*1024;
    if(n>kWorkingMemory || d->pngMemory>kWorkingMemory-n) {
        explain(d,"PNG 所需的单行解码工作内存超过可用预算");
        return nullptr;
    }
    auto* h=static_cast<PngBlock*>(malloc(sizeof(PngBlock)+size_t(n)));
    if(!h) return nullptr;
    h->size=n;
    d->pngMemory+=n;
    return h+1;
}
void pngFree(png_structp p,png_voidp v) {
    if(!v) return;
    auto* d=static_cast<Decode*>(png_get_mem_ptr(p));
    auto* h=static_cast<PngBlock*>(v)-1;
    d->pngMemory-=h->size;
    free(h);
}
bool loadPng(Decode* d,FILE* source) {
    png_structp p=png_create_read_struct_2(PNG_LIBPNG_VER_STRING,d,pngFail,pngWarn,d,pngAlloc,pngFree);
    if(!p) return false;
    png_infop info=png_create_info_struct(p);
    if(!info){png_destroy_read_struct(&p,nullptr,nullptr);return false;}
    bool ok=false;
    if(setjmp(png_jmpbuf(p))==0) {
        png_init_io(p,source);
        // Override libpng's default per-axis limits; actual I/O arithmetic and the
        // available physical cache remain checked before accepting any dimensions.
        png_set_user_limits(p,INT_MAX,INT_MAX);
        png_set_chunk_malloc_max(p,16u*1024*1024);
        png_read_info(p,info);
        const uint32_t w=png_get_image_width(p,info),h=png_get_image_height(p,info);
        const int depth=png_get_bit_depth(p,info),type=png_get_color_type(p,info);
        const bool transparency=png_get_valid(p,info,PNG_INFO_tRNS);
        if(type==PNG_COLOR_TYPE_PALETTE) png_set_palette_to_rgb(p);
        if(type==PNG_COLOR_TYPE_GRAY && depth<8) png_set_expand_gray_1_2_4_to_8(p);
        if(transparency) png_set_tRNS_to_alpha(p);
        if(depth==16) png_set_scale_16(p);
        if(type==PNG_COLOR_TYPE_GRAY || type==PNG_COLOR_TYPE_GRAY_ALPHA) png_set_gray_to_rgb(p);
        if(!(type&PNG_COLOR_MASK_ALPHA) && !transparency) png_set_add_alpha(p,255,PNG_FILLER_AFTER);
        const int passes=png_set_interlace_handling(p);
        png_read_update_info(p,info);
        if(png_get_rowbytes(p,info)==uint64_t(w)*4 && plan(d,w,h)) {
            ok=true;
            static const uint8_t xStart[]={0,4,0,2,0,1,0};
            static const uint8_t yStart[]={0,0,4,0,2,0,1};
            static const uint8_t yStride[]={8,8,8,4,4,2,2};
            const uint64_t extra=passes>1 ? (uint64_t(h)+1)/2 : 0;
            const uint64_t total=uint64_t(h)*passes+extra;
            if(!report(d,0,total)) ok=false;
            for(int pass=0;ok&&pass<passes;++pass) {
                for(uint32_t y=0;y<h;++y) {
                    const uint64_t rowOffset=uint64_t(y)*w*4;
                    const bool touched=passes==1 || (w>xStart[pass] && y>=yStart[pass] &&
                                        (y-yStart[pass])%yStride[pass]==0);
                    if(touched && passes>1 &&
                       !transfer(d->cache->fd,d->row,size_t(w)*4,rowOffset,false)) {
                        explain(d,"读取交错 PNG 缓存失败"); ok=false; break;
                    }
                    // Only touch disk on rows receiving pixels in this Adam7
                    // pass. Libpng still advances its row state for skipped rows.
                    png_read_row(p,touched?d->row:nullptr,nullptr);
                    if((touched&&!saveRow(d,y,passes==1)) ||
                        !report(d,uint64_t(pass)*h+y+1,total)) {ok=false;break;}
                }
            }
            // Every lower level samples even source rows. Complete them after
            // all seven passes, retaining at most two rows in RAM.
            for(uint32_t y=0;ok&&passes>1&&y<h;y+=2) {
                if(!transfer(d->cache->fd,d->row,size_t(w)*4,uint64_t(y)*w*4,false) ||
                   !saveLevels(d,y)||!report(d,uint64_t(h)*passes+(y/2)+1,total)) ok=false;
            }
            if(ok) png_read_end(p,info);
        }
    } else {
        ok=false;
    }
    png_destroy_read_struct(&p,&info,nullptr);
    return ok;
}

void diskRead(j_common_ptr c,backing_store_ptr b,void* dst,long pos,long bytes) {
    if(pos<0 || bytes<0 || !transfer(fileno(b->temp_file),dst,size_t(bytes),uint64_t(pos),false))
        ERREXIT(c,JERR_TFILE_READ);
}
void diskWrite(j_common_ptr c,backing_store_ptr b,void* src,long pos,long bytes) {
    if(pos<0 || bytes<0 || !transfer(fileno(b->temp_file),src,size_t(bytes),uint64_t(pos),true))
        ERREXIT(c,JERR_TFILE_WRITE);
}
void diskClose(j_common_ptr,backing_store_ptr b) { fclose(b->temp_file); }
}

extern "C" {
// libjpeg-turbo's default jmemnobs backend refuses virtual-array disk backing.
// Bind its documented internal backend contract from our application instead.
void* jpeg_get_small(j_common_ptr,size_t bytes){return malloc(bytes);}
void jpeg_free_small(j_common_ptr,void* p,size_t){free(p);}
void* jpeg_get_large(j_common_ptr,size_t bytes){return malloc(bytes);}
void jpeg_free_large(j_common_ptr,void* p,size_t){free(p);}
size_t jpeg_mem_available(j_common_ptr c,size_t,size_t maximum,size_t allocated) {
    // Preserve libjpeg-turbo's normal behavior for external decoder callers.
    if(!activeJpeg || c->client_data!=activeJpeg) return maximum;
    const size_t limit=c->mem->max_memory_to_use>0?size_t(c->mem->max_memory_to_use):0;
    return allocated<limit?std::min(maximum,limit-allocated):0;
}
long jpeg_mem_init(j_common_ptr){return 16*1024*1024;}
void jpeg_mem_term(j_common_ptr){}
void jpeg_open_backing_store(j_common_ptr c,backing_store_ptr b,long bytes) {
    auto* d=activeJpeg;
    if(!d || c->client_data!=d || bytes<0 || d->scratchClaim>kMaxOffset-uint64_t(bytes) ||
       d->cache->length>kMaxOffset-d->scratchClaim-uint64_t(bytes) ||
       !budget(d,d->cache->length+d->scratchClaim+uint64_t(bytes)))
        ERREXIT(c,JERR_NO_BACKING_STORE);
    const int fd=anonymousFile(d->cache->folder);
    if(fd<0) ERREXITS(c,JERR_TFILE_CREATE,"UltraView JPEG coefficient cache");
    if(ftruncate(fd,off_t(bytes))!=0) {
        close(fd);ERREXITS(c,JERR_TFILE_CREATE,"UltraView JPEG coefficient cache");
    }
    b->temp_file=fdopen(fd,"w+b");
    if(!b->temp_file){close(fd);ERREXITS(c,JERR_TFILE_CREATE,"UltraView JPEG coefficient cache");}
    d->scratchClaim+=uint64_t(bytes);
    b->read_backing_store=diskRead;
    b->write_backing_store=diskWrite;
    b->close_backing_store=diskClose;
}
}

namespace {
jlongArray fail(JNIEnv* env,const char* error) {
    if(!env->ExceptionCheck()){
        jclass c=env->FindClass("java/io/IOException");
        if(c) env->ThrowNew(c,error);
    }
    return nullptr;
}
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_zz_ultraview_ScanlineSource_nativeOpen(JNIEnv* env,jclass,jint input,jstring dir,jobject cb) {
    const char* path=env->GetStringUTFChars(dir,nullptr);
    if(!path) return nullptr;
    Cache* c=new(std::nothrow) Cache;
    if(!c){env->ReleaseStringUTFChars(dir,path);return fail(env,"图块缓存内存不足");}
    c->folder=path;
    Decode d{c,env,cb,nullptr};
    if(cb) {
        jclass contract=env->FindClass("com/zz/ultraview/ScanlineSource$Progress");
        if(contract) d.method=env->GetMethodID(contract,"onProgress","(JJ)Z");
        if(!d.method){delete c;env->ReleaseStringUTFChars(dir,path);return nullptr;}
    }
    int fd=dup(input); FILE* stream=nullptr;
    if(fd>=0) {
        if(lseek(fd,0,SEEK_SET)>=0) stream=fdopen(fd,"rb");
        if(!stream) close(fd);
    }
    bool ok=false;
    if(stream) {
        unsigned char head[8]{};
        size_t n=fread(head,1,sizeof(head),stream);
        if(fseeko(stream,0,SEEK_SET)==0) {
            if(n>=2 && head[0]==0xff&&head[1]==0xd8) ok=loadJpeg(&d,stream);
            else if(n==sizeof(head)&&png_sig_cmp(head,0,sizeof(head))==0) ok=loadPng(&d,stream);
            else explain(&d,"不是有效的 JPEG 或 PNG 文件");
        } else explain(&d,"需要支持随机访问的文件");
        fclose(stream);
    } else explain(&d,"无法读取源文件");
    free(d.row);free(d.lower);
    env->ReleaseStringUTFChars(dir,path);c->folder=nullptr;
    if(!ok || env->ExceptionCheck()) {
        delete c;return fail(env,d.error[0]?d.error:"JPEG/PNG 索引失败");
    }
    const jlong result[]={reinterpret_cast<jlong>(c),jlong(c->levels[0].w),jlong(c->levels[0].h)};
    jlongArray out=env->NewLongArray(3);
    if(out) env->SetLongArrayRegion(out,0,3,result);
    if(!out||env->ExceptionCheck()){delete c;return nullptr;}
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_zz_ultraview_ScanlineSource_nativeRead(JNIEnv* env,jclass,jlong handle,jint x,jint y,
        jint w,jint h,jint sample,jobject bitmap) {
    auto* c=reinterpret_cast<Cache*>(handle);
    if(!c || x<0 || y<0 || w<=0 || h<=0 || sample<=0 || uint64_t(x)+w>c->levels[0].w ||
       uint64_t(y)+h>c->levels[0].h) return env->NewStringUTF("图块范围无效");
    AndroidBitmapInfo info{};
    if(AndroidBitmap_getInfo(env,bitmap,&info)!=ANDROID_BITMAP_RESULT_SUCCESS ||
       info.format!=ANDROID_BITMAP_FORMAT_RGBA_8888 ||
       info.width!=(uint64_t(w)+sample-1)/sample || info.height!=(uint64_t(h)+sample-1)/sample)
        return env->NewStringUTF("图块像素格式或尺寸无效");
    unsigned lev=0;
    while(lev+1<c->n && (uint64_t(1)<<(lev+1))<=uint64_t(sample) &&
            uint64_t(sample)%(uint64_t(1)<<(lev+1))==0) ++lev;
    const auto l=c->levels[lev];
    const uint64_t step=uint64_t(sample)>>lev;
    const uint64_t offX=uint64_t(x)>>lev;
    void* pixels=nullptr;
    if(AndroidBitmap_lockPixels(env,bitmap,&pixels)!=ANDROID_BITMAP_RESULT_SUCCESS)
        return env->NewStringUTF("无法写入图块像素");
    bool ok=true;
    for(uint32_t j=0;j<info.height&&ok;++j) {
        auto* row=static_cast<uint8_t*>(pixels)+size_t(j)*info.stride;
        const uint64_t rowOffset=l.offset+(((uint64_t(y)>>lev)+uint64_t(j)*step)*l.w+offX)*4;
        if(step==1) {
            ok=transfer(c->fd,row,size_t(info.width)*4,rowOffset,false);
        } else {
            for(uint32_t i=0;i<info.width&&ok;++i)
                ok=transfer(c->fd,row+4ull*i,4,rowOffset+4ull*i*step,false);
        }
        if(ok) for(uint32_t i=0;i<info.width;++i) {
            auto* p=row+4ull*i;
            const unsigned a=p[3];
            if(a!=255) for(int k=0;k<3;++k) p[k]=(unsigned(p[k])*a+127)/255;
        }
    }
    AndroidBitmap_unlockPixels(env,bitmap);
    return ok ? nullptr : env->NewStringUTF("读取图块缓存失败");
}
extern "C" JNIEXPORT void JNICALL
Java_com_zz_ultraview_ScanlineSource_nativeClose(JNIEnv*,jclass,jlong handle) {
    delete reinterpret_cast<Cache*>(handle);
}
