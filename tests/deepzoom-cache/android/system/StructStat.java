package android.system;
import java.nio.file.attribute.FileTime;
import java.io.File;
public final class StructStat {
    public final long st_size,st_dev=7,st_ino,st_ctime;
    public final int st_mode=33188;
    public final Time st_mtim,st_ctim;
    public StructStat(File f,FileTime m,FileTime c,long ino){
        st_size=f.length();st_ino=ino;st_mtim=new Time(m);st_ctim=new Time(c);st_ctime=st_ctim.tv_sec;
    }
    public static final class Time {
        public final long tv_sec,tv_nsec;
        Time(FileTime t){tv_sec=t.toInstant().getEpochSecond();tv_nsec=t.toInstant().getNano();}
    }
}
