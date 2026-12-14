#pragma once
#include "pyramid.h"
#include <QtWidgets/QWidget>
#include <QtGui/QPainter>
#include <QtGui/QMouseEvent>
#include <QtGui/QWheelEvent>
#include <cmath>

namespace uv {
class Canvas final : public QWidget {
    Pyramid source;
    QPointF center, dragPoint;
    double zoom=1;
    int turns=0;
    bool fitted=true, dragging=false;
    QCache<QString,QImage> cache{128*1024};
    QSet<QString> pending,failed;
    QThreadPool pool;
    quint64 epoch=0;
    QImage overview;

    QPointF middle()const{return QPointF(width()/2.,height()/2.);}
    QTransform rotation()const{return QTransform().rotate(90*turns);}
    QTransform transform()const{
        QTransform t;
        t.translate(width()/2.,height()/2.);
        t.rotate(90*turns);
        t.scale(zoom,zoom);
        t.translate(-center.x(),-center.y());
        return t;
    }
    double fitZoom()const{
        const auto s=(turns%2)?source.size.transposed():source.size;
        return std::min(double(width())/s.width(),double(height())/s.height());
    }
    void constrain(){
        const auto span=(turns%2)?size().transposed():size();
        auto clamp=[this](double x,int total,int visible){
            double half=std::min(total*.5,visible*.5/zoom);
            return std::clamp(x,half,total-half);
        };
        center={clamp(center.x(),source.size.width(),span.width()),
                clamp(center.y(),source.size.height(),span.height())};
        update();
        if(changed)changed(zoom*devicePixelRatioF());
    }
    void zoomAt(QPointF pos,double next) {
        if(empty())return;
        const QPointF anchor=transform().inverted().map(pos);
        fitted=false;
        zoom=std::clamp(next,std::min(fitZoom()*.5,1/devicePixelRatioF()),16/devicePixelRatioF());
        center=anchor-rotation().inverted().map(pos-middle())/zoom;
        constrain();
    }
    // No long download queue. Once a slot frees up, choose from the current viewport again.
    void request(const QString &id){
        if(pending.size()>=8||pending.contains(id)||failed.contains(id))return;
        pending.insert(id);
        const auto ticket=epoch;
        pool.start([this,id,ticket](){
            QImage image(id);
            QMetaObject::invokeMethod(this,[this,id,ticket,image](){
                if(ticket!=epoch)return;
                pending.remove(id);
                if(image.isNull())failed.insert(id);
                else cache.insert(id,new QImage(image),int(image.sizeInBytes()/1024)+1);
                update();
            },Qt::QueuedConnection);
        });
    }
public:
    std::function<void(double)> changed;
    Canvas(){pool.setMaxThreadCount(4);setCursor(Qt::OpenHandCursor);}
    ~Canvas()override{pool.clear();pool.waitForDone();}
    bool empty()const{return source.path.isEmpty();}
    void open(const Pyramid &p){
        ++epoch;pool.clear();pending.clear();failed.clear();cache.clear();
        source=p;turns=0;
        overview=QImage(p.path+tileName(std::min(p.top,8),0,0));
        fit();
    }
    void fit(){
        if(empty())return;
        fitted=true;center=QPointF(source.size.width()*.5,source.size.height()*.5);
        zoom=fitZoom();constrain();
    }
    void actual(){zoomAt(middle(),1/devicePixelRatioF());}
    void magnify(double factor){zoomAt(middle(),zoom*factor);}
    void rotate(){if(empty())return;turns=(turns+1)%4;if(fitted)fit();else constrain();}
    bool settled()const{return !empty()&&pending.isEmpty()&&failed.isEmpty()&&!cache.isEmpty();}
protected:
    void resizeEvent(QResizeEvent*)override{if(!empty()){if(fitted)fit();else constrain();}}
    void wheelEvent(QWheelEvent *e)override{
        double steps=e->angleDelta().y()/120.;
        if(!steps)steps=e->pixelDelta().y()/100.;
        zoomAt(e->position(),zoom*std::pow(1.22,steps));e->accept();
    }
    void mouseDoubleClickEvent(QMouseEvent *e)override{
        if(fitted)zoomAt(e->position(),1/devicePixelRatioF());else fit();
    }
    void mousePressEvent(QMouseEvent *e)override{
        if(e->button()==Qt::LeftButton){dragPoint=e->position();dragging=true;setCursor(Qt::ClosedHandCursor);}
    }
    void mouseReleaseEvent(QMouseEvent*)override{dragging=false;setCursor(Qt::OpenHandCursor);}
    void mouseMoveEvent(QMouseEvent *e)override{
        if(!dragging||empty())return;
        center-=rotation().inverted().map(e->position()-dragPoint)/zoom;
        dragPoint=e->position();constrain();
    }
    void paintEvent(QPaintEvent *)override{
        QPainter paint(this);
        paint.fillRect(rect(),QColor("#0b0e14"));
        if(empty())return;
        const double dpr=devicePixelRatioF();
        const int shift=std::clamp(int(std::floor(-std::log2(zoom*dpr))),0,source.top);
        const double scale=std::ldexp(1.,shift), step=256*scale;
        const auto world=transform();
        const QRectF visible=world.inverted().mapRect(QRectF(rect())).intersected(QRectF(QPointF(),source.size));
        if(visible.isEmpty())return;
        QVector<QPoint> tiles;
        for(int y=int(visible.top()/step);y<std::ceil(visible.bottom()/step);++y)
            for(int x=int(visible.left()/step);x<std::ceil(visible.right()/step);++x)tiles.append({x,y});
        const QPointF focus=center/step-QPointF(.5,.5);
        std::sort(tiles.begin(),tiles.end(),[focus](QPoint a,QPoint b){
            return (QPointF(a)-focus).manhattanLength()<(QPointF(b)-focus).manhattanLength();
        });
        paint.setRenderHint(QPainter::SmoothPixmapTransform,true);
        // Translate to a physical-pixel origin, then snap shared edges once for both neighbours.
        const auto origin=world.map(QPointF());
        auto snap=[dpr](double x){return std::round(x*dpr)/dpr;};
        paint.translate(snap(origin.x()),snap(origin.y()));
        paint.rotate(90*turns);
        for(const QPoint tile:tiles){
            const int x=tile.x(),y=tile.y();
            const double left=x*step,top=y*step;
            const double right=std::min(left+step,double(source.size.width()));
            const double bottom=std::min(top+step,double(source.size.height()));
            QRectF dest(QPointF(snap(left*zoom),snap(top*zoom)),QPointF(snap(right*zoom),snap(bottom*zoom)));
            const QString id=source.path+tileName(source.top-shift,x,y);
            QImage *image=cache.object(id);
            if(!image)request(id);
            int ancestor=0;
            while(!image&&ancestor<source.top-shift&&ancestor<8){
                ++ancestor;
                image=cache.object(source.path+tileName(source.top-shift-ancestor,x>>ancestor,y>>ancestor));
            }
            if(!image){
                QRectF sample(left/source.size.width()*overview.width(),top/source.size.height()*overview.height(),
                    (right-left)/source.size.width()*overview.width(),(bottom-top)/source.size.height()*overview.height());
                paint.drawImage(dest,overview,sample);
                continue;
            }
            const double unit=std::ldexp(scale,ancestor);
            const int col=x>>ancestor,row=y>>ancestor;
            QRectF sample(left/unit-col*256+(col?1:0),top/unit-row*256+(row?1:0),
                          (right-left)/unit,(bottom-top)/unit);
            paint.drawImage(dest,*image,sample);
        }
    }
};
}
