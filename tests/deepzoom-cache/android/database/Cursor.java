package android.database;
public interface Cursor extends AutoCloseable {
    boolean moveToFirst();
    int getColumnIndex(String key);
    boolean isNull(int idx);
    String getString(int idx);
    long getLong(int idx);
    @Override void close();
}
