// Compile instead of main.cpp for offscreen integration tests.
#define main viewerMain
#include "main.cpp"
#undef main
int main(int argc,char **argv){
    if(argc==3&&QByteArray(argv[1])=="--prepare")return viewerMain(argc,argv);
    QApplication app(argc,argv);
    uv::identify();
    uv::Viewer w;w.show();app.processEvents();
    w.grab().save("home.png");
    w.open(app.arguments().at(1));
    uv::Canvas *canvas=nullptr;
    for(auto child:w.findChildren<QWidget*>())if(auto c=dynamic_cast<uv::Canvas*>(child))canvas=c;
    QElapsedTimer timer;timer.start();
    auto wait=[&](){
        do{
            app.processEvents();
            QThread::msleep(10);
            if(timer.elapsed()>20000)qFatal("Timed out loading viewport");
        }while(!canvas->settled());
    };
    wait();w.grab().save("fit.png");
    canvas->actual();wait();w.grab().save("actual.png");
    canvas->rotate();w.resize(913,658);wait();w.grab().save("rotate.png");
    canvas->magnify(2.5);wait();w.grab().save("zoom.png");
    return 0;
}
