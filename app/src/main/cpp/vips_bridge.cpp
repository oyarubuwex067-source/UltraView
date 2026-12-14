#include <jni.h>
#include <vips/vips.h>
#include <tiffio.h>
#include <algorithm>
#include <array>
#include <fcntl.h>
#include <memory>
#include <unistd.h>
#include <atomic>
#include <cerrno>
#include <cstdlib>
#include <cstdio>
#include <cstring>
#include <cstdint>
#include <exception>
#include <mutex>
#include <sys/statvfs.h>
#include <limits>
#include <string>

namespace {

std::mutex calls;  // vips TMPDIR is process-scoped. Serialize this bridge.
std::once_flag initialization;
bool available = false;

class Utf {
    JNIEnv* env;
    jstring arg;
    const char* value;
public:
    Utf(JNIEnv* e,jstring s):env(e),arg(s),value(s ? e->GetStringUTFChars(s,nullptr) : nullptr) {}
    ~Utf(){if(value) env->ReleaseStringUTFChars(arg,value);}
    const char* get() const { return value; }
};

class TempDirectory {
    std::string previous;
    bool restore;
public:
    explicit TempDirectory(const std::string& dir) : restore(std::getenv("TMPDIR")!=nullptr) {
        if(restore) previous=std::getenv("TMPDIR");
        setenv("TMPDIR",dir.c_str(),1);
    }
    ~TempDirectory(){ if(restore) setenv("TMPDIR",previous.c_str(),1);else unsetenv("TMPDIR"); }
};

class VImage {
    VipsImage* value=nullptr;
public:
    explicit VImage(VipsImage* image=nullptr):value(image){}
    ~VImage(){ if(value) g_object_unref(value); }
    VipsImage* get() const {return value;}
    VipsImage** put() {return &value;}
};

struct Progress {
    JavaVM* vm;
    jobject token;
    jmethodID isCancelled;
    jmethodID update;
    std::atomic<int> last{-1};
    std::atomic<int> stageStart{0},stageEnd{99};
    std::atomic<bool> cancelled{false};
};

bool notify(Progress* progress,int percent) {
    if(!progress || !progress->token) return true;
    if(progress->cancelled.load()) return false;
    JNIEnv* env=nullptr;
    const int state=progress->vm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6);
    const bool attached=state==JNI_EDETACHED;
#ifdef __ANDROID__
    const auto attachment=attached ? progress->vm->AttachCurrentThread(&env,nullptr) : JNI_OK;
#else
    const auto attachment=attached ? progress->vm->AttachCurrentThread(reinterpret_cast<void**>(&env),nullptr) : JNI_OK;
#endif
    if(attachment!=JNI_OK) {
        progress->cancelled.store(true);
        return false;
    }
    if(!env) return false;
    bool stop=env->CallBooleanMethod(progress->token,progress->isCancelled);
    if(!env->ExceptionCheck() && !stop) {
        int before=progress->last.load();
        while(before<percent) {
            if(progress->last.compare_exchange_weak(before,percent)) {
                env->CallVoidMethod(progress->token,progress->update,percent);
                break;
            }
        }
    }
    if(env->ExceptionCheck()) {
        // Do not leave an exception pending on a libvips worker attached to JNI.
        env->ExceptionClear();
        stop=true;
    }
    if(attached) progress->vm->DetachCurrentThread();
    if(stop) progress->cancelled.store(true);
    return !stop;
}

void onVipsProgress(VipsImage* image,VipsProgress* event,void* data) {
    int percent=event?event->percent:0;
    if(percent<0) percent=0;
    if(percent>100) percent=100;
    auto* state=static_cast<Progress*>(data);
    const int begin=state->stageStart.load(),end=state->stageEnd.load();
    if(!notify(state,begin+(end-begin)*percent/100)) vips_image_set_kill(image,TRUE);
}

class Signals {
    VipsImage* source;
    gulong signals[3]{};
public:
    Signals(VipsImage* image,Progress* progress):source(image) {
        vips_image_set_progress(image,TRUE);
        signals[0]=g_signal_connect(image,"preeval",G_CALLBACK(onVipsProgress),progress);
        signals[1]=g_signal_connect(image,"eval",G_CALLBACK(onVipsProgress),progress);
        signals[2]=g_signal_connect(image,"posteval",G_CALLBACK(onVipsProgress),progress);
    }
    ~Signals(){for(gulong h:signals) if(h) g_signal_handler_disconnect(source,h);}
};

jstring failure(JNIEnv* env,const char* context,Progress* p=nullptr) {
    if(p&&p->cancelled.load()) {vips_error_clear();return env->NewStringUTF("Deep Zoom indexing cancelled");}
    std::string out=context;
    const char* detail=vips_error_buffer();
    if(detail&&*detail) out.append(": ").append(detail, strnlen(detail,768));
    vips_error_clear();
    return env->NewStringUTF(out.c_str());
}

bool requiresBoundedFallback(VipsImage* image,const char* path) {
    // Upstream in-memory Adam7 and multi-scan JPEG paths are unsuitable for a
    // large-image viewer. The application has a streaming/disk fallback.
    int value=0;
    if(vips_image_get_typeof(image,"jpeg-multiscan") &&
       vips_image_get_int(image,"jpeg-multiscan",&value)==0 && value!=0) return true;
    const char* loader=vips_foreign_find_load(path);
    return loader && (std::strstr(loader,"Png") || std::strstr(loader,"png")) &&
       vips_image_get_typeof(image,"interlaced") &&
       vips_image_get_int(image,"interlaced",&value)==0 && value!=0;
}

jstring boundedCodec(JNIEnv* env,VipsImage* image) {
    char reason[40];
    int orientation=vips_image_get_orientation(image);
    if(orientation<1||orientation>8) orientation=1;
    std::snprintf(reason,sizeof(reason),"UV_NEEDS_BOUNDED_CODEC:%d",orientation);
    vips_error_clear();
    return env->NewStringUTF(reason);
}

bool hasSpaceForOrientation(VipsImage* image,const std::string& directory) {
    struct statvfs volume{};
    if(statvfs(directory.c_str(),&volume)!=0 || volume.f_frsize==0) return false;
    using Size=uint64_t;
    constexpr Size max=std::numeric_limits<Size>::max(),reserve=64ULL*1024*1024;
    const Size free=Size(volume.f_bavail)>max/volume.f_frsize ? max : Size(volume.f_bavail)*volume.f_frsize;
    const Size pixel=Size(vips_format_sizeof(vips_image_get_format(image)))*vips_image_get_bands(image);
    const Size area=Size(vips_image_get_width(image))*Size(vips_image_get_height(image));
    return pixel>0&&area<=(max-reserve)/pixel&&free>=area*pixel+reserve;
}

bool ensureVips() {
    std::call_once(initialization,[] {
        available=VIPS_INIT("UltraView")==0;
        if(available && !vips_type_find("VipsOperation","dzsave")) {
            vips_error("UltraView","Deep Zoom operation missing from libvips build");
            available=false;
        }
        if(available) {
            // Important: this constrains the libvips operation cache, not a
            // claim about total memory during a build.
            vips_cache_set_max(0);
            vips_cache_set_max_mem(16u*1024*1024);
            vips_cache_set_max_files(0);
            vips_concurrency_set(2);
        }
    });
    return available;
}
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_zz_ultraview_VipsBridge_nativeBuild(JNIEnv* env,jclass,jstring inputPath,jstring dziBase,jobject token,jint forcedOrientation) {
    std::lock_guard<std::mutex> lock(calls);
    Utf input(env,inputPath), output(env,dziBase);
    if(env->ExceptionCheck()) return nullptr;
    if(!input.get() || !output.get()) return env->NewStringUTF("Missing Deep Zoom path");
    try {
        const std::string base(output.get());
        const auto separator=base.find_last_of('/');
        if(separator==std::string::npos || separator==0) return env->NewStringUTF("Invalid Deep Zoom staging path");
        const auto folder=base.substr(0,separator);
        TempDirectory temporary(folder);
        if(!ensureVips()) return failure(env,"libvips initialization failed");
        vips_error_clear();

        struct GlobalToken {
            JNIEnv* env;
            jobject value;
            ~GlobalToken(){if(value) env->DeleteGlobalRef(value);}
        } keep{env,token ? env->NewGlobalRef(token) : nullptr};
        if(env->ExceptionCheck()) return nullptr;
        Progress progress{};
        if(token) {
            if(env->GetJavaVM(&progress.vm)!=JNI_OK) return env->NewStringUTF("Cannot initialize Deep Zoom progress");
            jclass cl=env->GetObjectClass(token);
            if(!cl) return nullptr;
            progress.isCancelled=env->GetMethodID(cl,"isCancelled","()Z");
            progress.update=env->GetMethodID(cl,"progress","(I)V");
            if(!progress.isCancelled||!progress.update) return nullptr;
            progress.token=keep.value;
        }
        if(!notify(&progress,0)) return failure(env,"Cancelled",&progress);

        VImage image(vips_image_new_from_file(input.get(),"access",VIPS_ACCESS_SEQUENTIAL,
            "fail_on",VIPS_FAIL_ON_ERROR,nullptr));
        if(!image.get()) return failure(env,"Cannot open image for Deep Zoom");
        if(requiresBoundedFallback(image.get(),input.get())) return boundedCodec(env,image.get());
        if(forcedOrientation>=1&&forcedOrientation<=8)
            vips_image_set_int(image.get(),VIPS_META_ORIENTATION,forcedOrientation);
        VImage disk, oriented, rgb, display;
        VipsImage* ready=image.get();
        // A rotation may ask for non-monotonic rows. Materialize to a temporary
        // native file rather than reversal on a sequential source or a bitmap.
        if(vips_image_get_orientation(ready)!=1) {
            if(!hasSpaceForOrientation(ready,folder))
                return failure(env,"Not enough disk space to orient this image");
            progress.stageEnd.store(25);
            *disk.put()=vips_image_new_temp_file("%s.v");
            if(!disk.get()) return failure(env,"Cannot allocate temporary orientation storage");
            Signals progressForDisk(ready,&progress);
            if(vips_image_write(ready,disk.get())) return failure(env,"Cannot stage EXIF orientation",&progress);
            if(vips_autorot(disk.get(),oriented.put(),nullptr))
                return failure(env,"Cannot apply EXIF orientation",&progress);
            ready=oriented.get();
            progress.stageStart.store(25);
            progress.stageEnd.store(99);
        }
        // Display tiles are explicitly sRGB8. Preserve source dimensions and
        // apply range-aware RGB16/GREY16 conversion, not raw integer clipping.
        if(vips_image_get_interpretation(ready)!=VIPS_INTERPRETATION_sRGB) {
            if(vips_colourspace(ready,rgb.put(),VIPS_INTERPRETATION_sRGB,nullptr))
                return failure(env,"Cannot convert image to display sRGB",&progress);
            ready=rgb.get();
        }
        if(vips_image_get_format(ready)!=VIPS_FORMAT_UCHAR) {
            if(vips_cast(ready,display.put(),VIPS_FORMAT_UCHAR,"shift",TRUE,nullptr))
                return failure(env,"Cannot convert image to 8-bit display tiles",&progress);
            ready=display.get();
        }
        if(!notify(&progress,0)) return failure(env,"Cancelled",&progress);
        Signals progressForDzi(ready,&progress);
        if(vips_dzsave(ready,base.c_str(),
              "layout",VIPS_FOREIGN_DZ_LAYOUT_DZ,
              "tile_size",256,"overlap",1,
              "depth",VIPS_FOREIGN_DZ_DEPTH_ONEPIXEL,
              "suffix",".png[compression=3]",
              "skip_blanks",-1,
              "keep",VIPS_FOREIGN_KEEP_NONE,
              nullptr)) return failure(env,"Deep Zoom generation failed",&progress);
        if(!notify(&progress,100)) return failure(env,"Cancelled",&progress);
        return nullptr;
    } catch(const std::exception&) {
        return env->NewStringUTF("Deep Zoom ran out of native resources");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_zz_ultraview_VipsBridge_nativePreview(JNIEnv* env,jclass,jstring inputPath,jstring outputPng,jobject token) {
    std::lock_guard<std::mutex> lock(calls);
    Utf input(env,inputPath), output(env,outputPng);
    if(env->ExceptionCheck()) return nullptr;
    if(!input.get() || !output.get()) return env->NewStringUTF("Missing preview path");
    try {
        const std::string path(output.get());
        const auto separator=path.find_last_of('/');
        if(separator==std::string::npos || separator==0) return env->NewStringUTF("Invalid preview staging path");
        TempDirectory temporary(path.substr(0,separator));
        if(!ensureVips()) return failure(env,"libvips initialization failed");
        vips_error_clear();

        struct GlobalToken {
            JNIEnv* env;
            jobject value;
            ~GlobalToken(){if(value) env->DeleteGlobalRef(value);}
        } keep{env,token ? env->NewGlobalRef(token) : nullptr};
        if(env->ExceptionCheck()) return nullptr;
        Progress progress{};
        if(token) {
            if(env->GetJavaVM(&progress.vm)!=JNI_OK) return env->NewStringUTF("Cannot initialize preview progress");
            jclass cl=env->GetObjectClass(token);
            if(!cl) return nullptr;
            progress.isCancelled=env->GetMethodID(cl,"isCancelled","()Z");
            progress.update=env->GetMethodID(cl,"progress","(I)V");
            if(!progress.isCancelled||!progress.update) return nullptr;
            progress.token=keep.value;
        }
        if(!notify(&progress,0)) return failure(env,"Cancelled",&progress);
        VImage header(vips_image_new_from_file(input.get(),"access",VIPS_ACCESS_SEQUENTIAL,
            "fail_on",VIPS_FAIL_ON_ERROR,nullptr));
        if(!header.get()) return failure(env,"Cannot open image for preview");
        if(requiresBoundedFallback(header.get(),input.get())) return boundedCodec(env,header.get());
        VImage thumb;
        // Filename API retains JPEG integer reduction and TIFF level selection.
        if(vips_thumbnail(input.get(),thumb.put(),1200,
              "height",1200,"size",VIPS_SIZE_DOWN,
              "fail_on",VIPS_FAIL_ON_ERROR,
              nullptr)) return failure(env,"Cannot initialize preview",&progress);
        Signals signals(thumb.get(),&progress);
        if(vips_pngsave(thumb.get(),output.get(),"compression",3,"keep",VIPS_FOREIGN_KEEP_NONE,nullptr))
            return failure(env,"Cannot write preview",&progress);
        if(!notify(&progress,100)) return failure(env,"Cancelled",&progress);
        return nullptr;
    } catch(const std::exception&) {
        return env->NewStringUTF("Preview ran out of native resources");
    }
}

namespace {
constexpr int DZI_TILE = 256;
constexpr int DZI_OVERLAP = 1;

class Fd {
public:
    const int fd;
    explicit Fd(const char* path) : fd(::open(path, O_RDONLY | O_CLOEXEC)) {}
    ~Fd() { if (fd >= 0) ::close(fd); }
};

struct TiffCloser { void operator()(TIFF* t) const { if (t) TIFFClose(t); } };
struct TiffOptionsCloser {
    void operator()(TIFFOpenOptions* o) const { if (o) TIFFOpenOptionsFree(o); }
};

int ceilHalf(int value) { return value / 2 + value % 2; }
int levelCount(int w, int h) {
    int n = 0;
    for (int d = std::max(w, h); d > 1; d = ceilHalf(d)) ++n;
    return n;
}

bool dimensions(VipsImage* image, int& w, int& h) {
    if (!image) return false;
    w = vips_image_get_width(image);
    h = vips_image_get_height(image);
    if (vips_image_get_orientation(image) >= 5) std::swap(w, h);
    return w > 0 && h > 0;
}

struct RegionLevel {
    int w = 0, h = 0, subifd = -2;
    bool synthetic = false;
};

struct Region {
    Fd file;
    const std::string path;
    std::array<RegionLevel,32> levels{};
    uint32_t mask = 0;
    int top = -1;
    explicit Region(const char* original)
        : file(original), path("/proc/self/fd/" + std::to_string(file.fd)) {}
};

bool tiledDirectory(TIFF* tiff, int& w, int& h, uint16_t orientation) {
    uint32_t width=0,height=0,tw=0,th=0;
    uint16_t planar=0,orient=0;
    if (!TIFFIsTiled(tiff) ||
        !TIFFGetField(tiff,TIFFTAG_IMAGEWIDTH,&width) ||
        !TIFFGetField(tiff,TIFFTAG_IMAGELENGTH,&height) ||
        !TIFFGetField(tiff,TIFFTAG_TILEWIDTH,&tw) ||
        !TIFFGetField(tiff,TIFFTAG_TILELENGTH,&th) ||
        !TIFFGetFieldDefaulted(tiff,TIFFTAG_PLANARCONFIG,&planar) ||
        !TIFFGetFieldDefaulted(tiff,TIFFTAG_ORIENTATION,&orient) ||
        orient != orientation || planar != PLANARCONFIG_CONTIG ||
        width==0 || height==0 || width>INT32_MAX || height>INT32_MAX ||
        tw<16 || th<16 || tw>512 || th>512 ||
        TIFFNumberOfTiles(tiff)>1000000 || TIFFTileSize64(tiff)==0 ||
        TIFFTileSize64(tiff)>2u*1024*1024)
        return false;
    w=static_cast<int>(width); h=static_cast<int>(height);
    if (orient >= 5) std::swap(w,h);
    return true;
}

VipsImage* loadTiled(Region* region,int subifd) {
    VipsImage* image = nullptr;
    if (vips_tiffload(region->path.c_str(), &image, "access", VIPS_ACCESS_RANDOM,
                "autorotate", TRUE,"subifd",subifd,"fail_on",VIPS_FAIL_ON_ERROR,nullptr))
        return nullptr;
    return image;
}

bool javaCancelled(JNIEnv* env,jobject token) {
    if(!token) return false;
    jclass cl=env->GetObjectClass(token);
    if(!cl) return true;
    jmethodID check=env->GetMethodID(cl,"isCancelled","()Z");
    env->DeleteLocalRef(cl);
    if(!check || env->ExceptionCheck()) return true;
    bool stop=env->CallBooleanMethod(token,check);
    return stop || env->ExceptionCheck();
}

struct ClearErrors { ~ClearErrors() { vips_error_clear(); } };
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_zz_ultraview_VipsBridge_nativeDimensions(JNIEnv* env,jclass,jstring inputPath) {
    Utf p(env,inputPath);
    if (!p.get() || env->ExceptionCheck() || !ensureVips()) return 0;
    ClearErrors clear;
    int w=0,h=0;
    VImage image(vips_image_new_from_file(p.get(),"access",VIPS_ACCESS_SEQUENTIAL,
        "fail_on",VIPS_FAIL_ON_ERROR,nullptr));
    if(!dimensions(image.get(),w,h)) return 0;
    return (jlong(w) << 32) | uint32_t(h);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_zz_ultraview_VipsBridge_nativeRegionOpen(JNIEnv* env,jclass,jstring inputPath) {
    Utf p(env,inputPath);
    if (!p.get() || env->ExceptionCheck() || !ensureVips()) return nullptr;
    ClearErrors clear;
    try {
        auto region=std::make_unique<Region>(p.get());
        if(region->file.fd < 0 || !vips_foreign_find_load(region->path.c_str()))
            return nullptr;
        const char* loader=vips_foreign_find_load(region->path.c_str());
        if(!loader || !std::strstr(loader,"Tiff")) return nullptr;
        std::unique_ptr<TIFFOpenOptions,TiffOptionsCloser> opt(TIFFOpenOptionsAlloc());
        if(!opt) return nullptr;
        // Do not mmap a multi-GB source. Cap single IFD allocations while probing.
        TIFFOpenOptionsSetMaxSingleMemAlloc(opt.get(),16u*1024*1024);
        std::unique_ptr<TIFF,TiffCloser> tiff(TIFFOpenExt(region->path.c_str(),"rm",opt.get()));
        if(!tiff) return nullptr;
        int w=0,h=0;
        uint16_t orientation=0;
        if(!TIFFGetFieldDefaulted(tiff.get(),TIFFTAG_ORIENTATION,&orientation) ||
           orientation<1 || orientation>8 || !tiledDirectory(tiff.get(),w,h,orientation))
            return nullptr;
        const int top=region->top=levelCount(w,h);
        region->levels[top]={w,h,-1,false};
        region->mask=uint32_t(1)<<top;
        for(int i=top-1;i>=0;--i)
            region->levels[i]={ceilHalf(region->levels[i+1].w),ceilHalf(region->levels[i+1].h),-2,false};
        // Only SubIFDs are trusted as same-image reduced resolutions, not
        // arbitrary subsequent document pages. Never assume approximate sizes.
        uint16_t count=0; uint64_t* offsets=nullptr;
        if(TIFFGetField(tiff.get(),TIFFTAG_SUBIFD,&count,&offsets) && count<=31) {
            std::array<uint64_t,31> dirs{};
            std::copy_n(offsets,count,dirs.begin());
            for(int k=0;k<count;++k) {
                int sw=0,sh=0;
                uint32_t type=0;
                if(!TIFFSetSubDirectory(tiff.get(),dirs[k]) ||
                   !TIFFGetFieldDefaulted(tiff.get(),TIFFTAG_SUBFILETYPE,&type) ||
                   (type&FILETYPE_REDUCEDIMAGE)==0 ||
                   !tiledDirectory(tiff.get(),sw,sh,orientation)) continue;
                for(int i=0;i<top;++i)
                    if(region->levels[i].w==sw && region->levels[i].h==sh) {
                        region->levels[i].subifd=k;
                        region->mask|=uint32_t(1)<<i;
                    }
            }
        }
        // At most one 2x reduction between physically stored source levels.
        // Never recursively expand an overview request into an enormous scan.
        for(int i=top-1;i>=0;--i)
            if(region->levels[i].subifd==-2 && region->levels[i+1].subifd!=-2 &&
               !region->levels[i+1].synthetic) {
                region->levels[i].subifd=region->levels[i+1].subifd;
                region->levels[i].synthetic=true;
                region->mask|=uint32_t(1)<<i;
            }
        VImage image(loadTiled(region.get(),-1));
        // autorotate is applied lazily, but width/height already reflect it.
        if(!image.get() || vips_image_get_width(image.get())!=w || vips_image_get_height(image.get())!=h)
            return nullptr;
        jlongArray answer=env->NewLongArray(4);
        if(!answer) return nullptr;
        const jlong info[]={static_cast<jlong>(reinterpret_cast<intptr_t>(region.get())), w,h,region->mask};
        env->SetLongArrayRegion(answer,0,4,info);
        if(env->ExceptionCheck()) return nullptr;
        region.release();
        return answer;
    } catch(const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_zz_ultraview_VipsBridge_nativeRegionTile(JNIEnv* env,jclass,jlong handle,jint level,jint col,jint row,jobject token) {
    auto* region=reinterpret_cast<Region*>(static_cast<intptr_t>(handle));
    if(!region || level<0 || level>region->top || col<0 || row<0 ||
       !(region->mask & (uint32_t(1)<<level)) || javaCancelled(env,token)) return nullptr;
    ClearErrors clear;
    try {
        const auto& l=region->levels[level];
        const int64_t x=int64_t(col)*DZI_TILE,y=int64_t(row)*DZI_TILE;
        if(x>=l.w || y>=l.h) return nullptr;
        const int left=static_cast<int>(std::max<int64_t>(0,x-DZI_OVERLAP));
        const int top=static_cast<int>(std::max<int64_t>(0,y-DZI_OVERLAP));
        const int right=static_cast<int>(std::min<int64_t>(l.w,x+DZI_TILE+DZI_OVERLAP));
        const int bottom=static_cast<int>(std::min<int64_t>(l.h,y+DZI_TILE+DZI_OVERLAP));
        VImage file(loadTiled(region,l.subifd));
        if(!file.get()) return nullptr;
        const int fw=vips_image_get_width(file.get()),fh=vips_image_get_height(file.get());
        const int scale=l.synthetic?2:1;
        const int w=right-left,h=bottom-top,sx=left*scale,sy=top*scale;
        // Pad only the bounded crop's last odd source column/row before 2x reduction.
        const int sw=std::min(w*scale,fw-sx),sh=std::min(h*scale,fh-sy);
        if(sw<=0 || sh<=0 || sw < w*scale-1 || sh < h*scale-1) return nullptr;
        VImage crop,padded,down,rgb,display;
        if(vips_extract_area(file.get(),crop.put(),sx,sy,sw,sh,nullptr)) return nullptr;
        VipsImage* out=crop.get();
        if(l.synthetic) {
            if((sw!=w*scale || sh!=h*scale)) {
                if(vips_embed(out,padded.put(),0,0,w*scale,h*scale,"extend",VIPS_EXTEND_COPY,nullptr)) return nullptr;
                out=padded.get();
            }
            if(vips_subsample(out,down.put(),2,2,nullptr)) return nullptr;
            out=down.get();
        }
        if(vips_image_get_interpretation(out)!=VIPS_INTERPRETATION_sRGB) {
            if(vips_colourspace(out,rgb.put(),VIPS_INTERPRETATION_sRGB,nullptr)) return nullptr;
            out=rgb.get();
        }
        if(vips_image_get_format(out)!=VIPS_FORMAT_UCHAR) {
            if(vips_cast(out,display.put(),VIPS_FORMAT_UCHAR,"shift",TRUE,nullptr)) return nullptr;
            out=display.get();
        }
        void* buf=nullptr; size_t size=0;
        const int result=vips_pngsave_buffer(out,&buf,&size,"compression",3,"keep",VIPS_FOREIGN_KEEP_NONE,nullptr);
        std::unique_ptr<void,decltype(&g_free)> bytes(buf,g_free);
        if(result || !buf || size==0 || size>2*1024*1024 || javaCancelled(env,token)) return nullptr;
        jbyteArray output=env->NewByteArray(static_cast<jsize>(size));
        if(output) env->SetByteArrayRegion(output,0,static_cast<jsize>(size),reinterpret_cast<jbyte*>(buf));
        return output;
    } catch(const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_zz_ultraview_VipsBridge_nativeRegionClose(JNIEnv*,jclass,jlong handle) {
    delete reinterpret_cast<Region*>(static_cast<intptr_t>(handle));
}
