#pragma once
#include <QtCore/QtCore>

namespace uv {
inline QString cacheRoot() {
    return QStandardPaths::writableLocation(QStandardPaths::CacheLocation)+"/tiles-v1";
}
inline QString tileName(int level,int x,int y) {
    return QString("/image_files/%1/%2_%3.png").arg(level).arg(x).arg(y);
}
struct Pyramid {
    QString path;
    QSize size;
    int top=0;
    bool read(const QString &directory) {
        QFile xml(directory+"/image.dzi");
        if(!xml.open(QIODevice::ReadOnly)||xml.size()>8192) return false;
        QXmlStreamReader reader(&xml);
        if(!reader.readNextStartElement()||reader.name()!=u"Image")return false;
        const auto a=reader.attributes();
        if(a.value("Format")!=u"png"||a.value("TileSize")!=u"256"||a.value("Overlap")!=u"1")return false;
        if(!reader.readNextStartElement()||reader.name()!=u"Size")return false;
        size=QSize(reader.attributes().value("Width").toInt(),reader.attributes().value("Height").toInt());
        if(size.isEmpty())return false;
        top=0;
        while((1LL<<top)<qMax(size.width(),size.height()))++top;
        path=directory;
        return QFileInfo(path+tileName(0,0,0)).size()>0 &&
               QFileInfo(path+tileName(top,0,0)).size()>0 &&
               QFileInfo(path+tileName(top,(size.width()-1)/256,(size.height()-1)/256)).size()>0;
    }
};
int prepare(const QString &filename);
}
