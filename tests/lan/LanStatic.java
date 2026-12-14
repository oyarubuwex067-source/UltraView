package com.zz.ultraview;
import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.net.InetAddress;
public class LanStatic {
 static Object get(String name) throws Exception {
  Field f=LanViewer.class.getDeclaredField(name); f.setAccessible(true); return f.get(null);
 }
 public static void main(String[] args)throws Exception {
   byte[] html=(byte[])get("PAGE");
   String text=new String(html,StandardCharsets.UTF_8);
   String js=text.substring(text.indexOf("<script>")+8,text.indexOf("</script>"));
   String hash=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(js.getBytes(StandardCharsets.UTF_8)));
   if(!hash.equals(get("SCRIPT_HASH")))throw new AssertionError("CSP mismatch");
   Files.writeString(Path.of(args[0]),js);
   for(String address : new String[]{"0.0.0.0","127.0.0.1","8.8.8.8","::1"}){
     try{LanViewer.start(InetAddress.getByName(address),null,null);throw new AssertionError("bind accepted");}
     catch(java.io.IOException expected){if(!expected.getMessage().contains("IPv4"))throw expected;}
   }
   System.out.println("PASS: CSP exact bytes, browser HTML construction, reject non-LAN IPv4/wildcard/loopback");
 }
}
