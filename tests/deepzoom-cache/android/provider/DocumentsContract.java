package android.provider;
import android.net.Uri;
public final class DocumentsContract {
    public static String getDocumentId(Uri uri){var g=uri.getPathSegments();return g.get(g.size()-1);}
    public static final class Document {public static final String COLUMN_LAST_MODIFIED="last_modified";}
}
