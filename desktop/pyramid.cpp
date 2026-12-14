#include "pyramid.h"
#include <cstdio>
#include <stdexcept>

namespace uv {
namespace {
void require(bool ok,const char *message) {
    if(!ok)throw std::runtime_error(message);
}
void report(const QByteArray &line) {
    std::fwrite(line.constData(),1,line.size(),stdout);
    std::fputc('\n',stdout);
    std::fflush(stdout);
}

// Local file cache hint. Never use this sampled fingerprint as a content signature.
QString identity(const QString &path) {
    QFile f(path);
    require(f.open(QIODevice::ReadOnly),"无法读取文件，请检查路径和权限");
    const QByteArray header=f.peek(8);
    const QByteArray sig=header.left(4).toHex();
    require(header.startsWith("\xff\xd8")||header.startsWith("\x89PNG")||
        sig=="49492a00"||sig=="4d4d002a"||sig=="49492b00"||sig=="4d4d002b",
        "仅支持 JPEG、PNG、TIFF 和 BigTIFF");
    const QFileInfo info(f);
    const qint64 size=f.size(), chunk=qMin<qint64>(65536,size);
    QCryptographicHash h(QCryptographicHash::Sha256);
    h.addData(info.canonicalFilePath().toUtf8());
    h.addData(QByteArray::number(size)+":"+QByteArray::number(info.lastModified().toMSecsSinceEpoch())+
              ":"+QByteArray::number(info.metadataChangeTime().toMSecsSinceEpoch()));
    for(int i=0;i<5;++i){
        require(f.seek((size-chunk)*i/4),"无法定位原图");
        QByteArray part=f.read(chunk);
        require(part.size()==chunk,"读取原图失败");
        h.addData(part);
    }
    return QString::fromLatin1(h.result().toHex());
}

// Resolve the small libvips C ABI in the worker only. A codec crash cannot take down the UI.
class Codec {
    QLibrary lib;
    template<class F> F get(const char *symbol) {
        auto fn=lib.resolve(symbol);
        require(fn!=nullptr,"图像库不完整，请重新解压完整安装包");
        return reinterpret_cast<F>(fn);
    }
public:
    Codec() : lib(QCoreApplication::applicationDirPath()+
#ifdef Q_OS_WIN
                  "/vips.dll"
#else
                  "/libvips.so.42"
#endif
    ){
        require(lib.load(),"无法加载 libvips，请检查安装目录");
        require(get<int(*)(const char*)>("vips_init")("UltraView")==0,"无法初始化图像库");
        get<void(*)(int)>("vips_concurrency_set")(qBound(1,QThread::idealThreadCount()-1,8));
        get<void(*)(int)>("vips_cache_set_max")(0);
    }
    void build(const QString &input,const QString &out) {
        using Load=void*(*)(const char*,...);
        using Save=int(*)(void*,const char*,...);
        auto load=get<Load>("vips_image_new_from_file");
        auto save=get<Save>("vips_dzsave");
        auto release=get<void(*)(void*)>("g_object_unref");
        using Image=std::unique_ptr<void,decltype(release)>;
        Image image(load(input.toUtf8().constData(),"access",1,nullptr),release);
        require(bool(image),"无法解码这张图片，请检查格式和文件完整性");
        const int w=get<int(*)(void*)>("vips_image_get_width")(image.get());
        const int h=get<int(*)(void*)>("vips_image_get_height")(image.get());
        require(w>0&&h>0,"图片尺寸无效");
        report("SIZE "+QByteArray::number(w)+" "+QByteArray::number(h));
        require(save(image.get(),out.toUtf8().constData(),"tile_size",256,"overlap",1,
            "suffix",".png[compression=3]","skip_blanks",-1,"keep",0,nullptr)==0,
            "图块生成失败，请检查可用磁盘空间及原图编码");
    }
};
}
int prepare(const QString &filename) {
    try {
        const QString input=QFileInfo(filename).absoluteFilePath();
        const QString key=identity(input), root=cacheRoot(), target=root+"/"+key;
        require(QDir().mkpath(root),"无法创建缓存目录");
        QLockFile lock(target+".lock");
        require(lock.tryLock(0),"另一窗口正在处理这张图片");
        Pyramid p;
        if(p.read(target)){
            report("HIT "+key.toLatin1());
            return 0;
        }
        const QString stage=target+".partial";
        require(!QFileInfo(stage).isSymLink(),"缓存路径无效");
        if(QFileInfo::exists(stage))require(QDir(stage).removeRecursively(),"无法清理中断的缓存");
        require(QDir().mkpath(stage),"无法创建暂存目录");
        try {
            Codec codec;
            codec.build(input,stage+"/image");
            require(identity(input)==key,"图片在处理过程中发生变化，请重新打开");
            require(p.read(stage),"生成的图块不完整");
            require(!QFileInfo(target).isSymLink(),"缓存路径无效");
            if(QFileInfo::exists(target))require(QDir(target).removeRecursively(),"无法替换损坏的缓存");
            require(QDir().rename(stage,target),"无法保存图块缓存");
        }catch(...){QDir(stage).removeRecursively();throw;}
        report("READY "+key.toLatin1());
        return 0;
    }catch(const std::exception &e){
        report(QByteArray("ERROR ")+e.what());
        return 1;
    }
}
}
