#include "canvas.h"
#include <QApplication>
#include <QVBoxLayout>
#include <QLabel>
#include <QPushButton>
#include <QFileDialog>
#include <QDesktopServices>
#include <QShortcut>
#include <QDropEvent>
#include <cstdio>

namespace uv {
void identify(){
    QCoreApplication::setOrganizationName("UltraView");
    QCoreApplication::setApplicationName("UltraView");
    QCoreApplication::setApplicationVersion("0.1.0");
}
class Viewer final:public QWidget {
    Canvas *canvas=new Canvas;
    QWidget *header=new QWidget,*footer=new QWidget,*home=new QWidget;
    QLabel *message=new QLabel,*scale=new QLabel("100%");
    QProcess task;
    QString current,error;
    QPushButton *cancel=nullptr;
    bool stop=false;
    QPushButton* button(QBoxLayout *box,QString label,QString hint,std::function<void()> fn){
        auto b=new QPushButton(label);b->setToolTip(hint);b->setCursor(Qt::PointingHandCursor);
        b->setFocusPolicy(Qt::NoFocus);box->addWidget(b);
        connect(b,&QPushButton::clicked,this,[fn](){fn();});
        return b;
    }
    void shortcut(QKeySequence key,std::function<void()> fn){
        auto s=new QShortcut(key,this);
        connect(s,&QShortcut::activated,this,[fn](){fn();});
    }
    void fullscreen(){
        if(canvas->empty())return;
        bool enter=!isFullScreen();
        if(enter)wasMaximized=isMaximized();
        header->setVisible(!enter);footer->setVisible(!enter);
        if(enter)showFullScreen();else if(wasMaximized)showMaximized();else showNormal();
    }
    bool wasMaximized=false;
    void choose(){
        const auto name=QFileDialog::getOpenFileName(this,"选择图片",QString(),
            "图像 (*.jpg *.jpeg *.png *.tif *.tiff *.btf *.bigtiff);;全部文件 (*)");
        if(!name.isEmpty())open(name);
    }
    void readMessages(){
        while(task.canReadLine()){
            QByteArray line=task.readLine().trimmed();
            if(line.startsWith("ERROR "))error=QString::fromUtf8(line.mid(6));
            if(line.startsWith("SIZE "))message->setText(QString::fromUtf8(line.mid(5)).replace(" "," × ")+"    ·    正在生成本地图块…");
            if(line.startsWith("READY ")||line.startsWith("HIT ")){
                auto key=QString::fromLatin1(line.split(' ').last());
                if(!QRegularExpression("^[0-9a-f]{64}$").match(key).hasMatch())continue;
                Pyramid p;
                if(!p.read(cacheRoot()+"/"+key))continue;
                canvas->open(p);
                home->hide();canvas->show();footer->show();
                message->setText(QString("%1 × %2   ·   %3").arg(p.size.width()).arg(p.size.height())
                    .arg(line.startsWith("HIT ")?"缓存已复用":"原图就绪"));
                setWindowTitle(QFileInfo(current).fileName()+"  —  UltraView");
                QSettings().setValue("last",current);
                loaded=true;
            }
        }
    }
    bool loaded=false;
public:
    Viewer(){
        setWindowTitle("UltraView");resize(1040,720);setMinimumSize(680,420);setAcceptDrops(true);
        setStyleSheet(R"(
          QWidget{background:#0b0e14;color:#e8eef6;font-size:14px}
          #bar,#bar QLabel{background:#121822}
          #name{font-size:21px;font-weight:600}
          #muted{color:#a4b3c7;font-size:13px}
          #title{font-size:29px;font-weight:600}
          #mark{font-size:38px;color:#78e5d1;font-weight:700}
          QPushButton{border:0;border-radius:9px;background:transparent;color:#dfebf4;padding:9px 14px}
          QPushButton:hover{background:#253243}
          QPushButton:pressed{background:#344357}
          #primary{background:#76e2ce;color:#0c2525;font-weight:600;padding:11px 32px}
          #primary:hover{background:#a3f4e5}
          #link{color:#76e2ce}
        )");
        auto root=new QVBoxLayout(this);root->setContentsMargins(0,0,0,0);root->setSpacing(0);
        header->setObjectName("bar");footer->setObjectName("bar");
        auto top=new QHBoxLayout(header);top->setContentsMargins(22,10,14,10);
        auto name=new QLabel("UltraView");name->setObjectName("name");top->addWidget(name);top->addSpacing(14);
        message->setObjectName("muted");message->setText("桌面预览版   /   0.1");top->addWidget(message,1);
        cancel=button(top,"取消","取消预处理",[this]{stop=true;task.kill();});cancel->hide();
        button(top,"缓存目录","关闭图片后可手动清理对应图块",[this]{
            QDir().mkpath(cacheRoot());QDesktopServices::openUrl(QUrl::fromLocalFile(cacheRoot()));
        });
        button(top,"打开图片","Ctrl + O",[this]{choose();})->setObjectName("link");
        root->addWidget(header);root->addWidget(home,1);root->addWidget(canvas,1);root->addWidget(footer);
        auto start=new QVBoxLayout(home);start->setAlignment(Qt::AlignCenter);start->setSpacing(14);
        auto text=[start](QString label,QString style){
            auto t=new QLabel(label);t->setObjectName(style);t->setAlignment(Qt::AlignCenter);start->addWidget(t);
        };
        text("◈","mark");text("把大图拖到这里","title");text("JPEG    ·    PNG    ·    TIFF    ·    BigTIFF","muted");
        start->addSpacing(12);
        button(start,"选择图片","Ctrl + O",[this]{choose();})->setObjectName("primary");
        QString last=QSettings().value("last").toString();
        if(QFileInfo(last).isFile())button(start,"继续上次浏览",last,[this,last]{open(last);});
        auto bottom=new QHBoxLayout(footer);bottom->setContentsMargins(16,10,16,10);bottom->addStretch();
        button(bottom,"适应","F",[this]{canvas->fit();});
        button(bottom,"−","缩小",[this]{canvas->magnify(1/1.25);});
        scale->setAlignment(Qt::AlignCenter);scale->setMinimumWidth(76);bottom->addWidget(scale);
        canvas->changed=[this](double z){scale->setText(QString::number(z*100,'f',z<.1?2:1)+"%");};
        button(bottom,"＋","放大",[this]{canvas->magnify(1.25);});
        button(bottom,"1 : 1","原始像素，按 1",[this]{canvas->actual();});
        button(bottom,"旋转","R",[this]{canvas->rotate();});
        button(bottom,"全屏","F11 / Esc",[this]{fullscreen();});bottom->addStretch();
        canvas->hide();footer->hide();
        shortcut(QKeySequence::Open,[this]{choose();});
        shortcut(Qt::Key_F11,[this]{fullscreen();});
        shortcut(Qt::Key_Escape,[this]{if(isFullScreen())fullscreen();});
        shortcut(Qt::Key_F,[this]{canvas->fit();});
        shortcut(Qt::Key_1,[this]{canvas->actual();});
        shortcut(Qt::Key_R,[this]{canvas->rotate();});
        shortcut(Qt::Key_Equal,[this]{canvas->magnify(1.25);});
        shortcut(Qt::Key_Minus,[this]{canvas->magnify(1/1.25);});
        connect(&task,&QProcess::readyReadStandardOutput,this,[this]{readMessages();});
        connect(&task,&QProcess::finished,this,[this](int,QProcess::ExitStatus){
            readMessages();cancel->hide();
            if(!loaded)message->setText(stop?"已取消":error.isEmpty()?"未能打开图片，请检查可用空间和格式":error);
        });
        connect(&task,&QProcess::errorOccurred,this,[this](QProcess::ProcessError e){
            if(e==QProcess::FailedToStart){message->setText("无法启动解码进程");cancel->hide();}
        });
    }
    ~Viewer()override{
        task.disconnect(this);
        if(task.state()!=QProcess::NotRunning){task.kill();task.waitForFinished(3000);}
    }
    void open(QString path){
        if(task.state()!=QProcess::NotRunning){message->setText("请先取消当前任务");return;}
        if(isFullScreen())fullscreen();
        current=QFileInfo(path).absoluteFilePath();stop=false;loaded=false;error.clear();
        cancel->show();message->setText("正在检查本地缓存…");
        task.start(QCoreApplication::applicationFilePath(),{"--prepare",current});
    }
    void dragEnterEvent(QDragEnterEvent *e)override{
        if(e->mimeData()->hasUrls()&&e->mimeData()->urls().first().isLocalFile())e->acceptProposedAction();
    }
    void dropEvent(QDropEvent *e)override{
        const auto urls=e->mimeData()->urls();
        if(!urls.isEmpty()&&urls.first().isLocalFile()){open(urls.first().toLocalFile());e->acceptProposedAction();}
    }
};
}
int main(int argc,char **argv){
    if(argc==3&&QByteArray(argv[1])=="--prepare"){
        QCoreApplication app(argc,argv);uv::identify();return uv::prepare(app.arguments().at(2));
    }
    QApplication app(argc,argv);uv::identify();
    uv::Viewer viewer;viewer.show();
    if(argc==2)viewer.open(app.arguments().at(1));
    return app.exec();
}
