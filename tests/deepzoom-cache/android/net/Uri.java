package android.net;
import java.util.List;
public final class Uri {
    final java.net.URI uri;
    public Uri(String value){uri=java.net.URI.create(value);}
    public String getAuthority(){return uri.getAuthority();}
    public String getScheme(){return uri.getScheme();}
    public List<String> getPathSegments(){return java.util.Arrays.asList(uri.getPath().split("/"));}
    public Uri normalizeScheme(){return this;}
    public String toString(){return uri.toString();}
}
