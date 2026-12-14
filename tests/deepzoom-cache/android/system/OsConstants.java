package android.system;
public final class OsConstants {
    public static final int O_RDONLY=0,SEEK_CUR=1;
    public static boolean S_ISREG(int mode){return mode==33188;}
}
