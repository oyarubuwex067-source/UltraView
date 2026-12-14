package com.zz.ultraview;
import java.io.*;
import java.nio.file.*;
final class VipsBridge {
    interface Token {boolean isCancelled();void progress(int percent);}
    static boolean normalizationRequired, failOnce;
    static int builds;
    static boolean hardKill;
    static long nativeDimensions(String path){return (1L<<32)|1;}
    static String nativePreview(String path,String preview,Token token){
        try{Files.write(Path.of(preview),new byte[]{1});return null;}catch(IOException e){return e.toString();}
    }
    static String nativeBuild(String path,String base,Token token,int orientation){
        builds++;
        if(normalizationRequired&&orientation==0)return "UV_NEEDS_BOUNDED_CODEC:1";
        try{
            Files.writeString(Path.of(base+".dzi"),"<Image TileSize=\"256\" Overlap=\"1\" Format=\"png\"><Size Width=\"1\" Height=\"1\"/></Image>");
            Files.createDirectories(Path.of(base+"_files/0"));
            Files.write(Path.of(base+"_files/0/0_0.png"),new byte[]{1,2,3});
            if(hardKill)Runtime.getRuntime().halt(73);
            if(failOnce){failOnce=false;return "artificial interruption after partial tile";}
            return null;
        }catch(IOException e){return e.toString();}
    }
}
