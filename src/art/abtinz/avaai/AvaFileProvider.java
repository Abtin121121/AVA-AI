package art.abtinz.avaai;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal framework-only FileProvider used to share saved result files
 * (content://art.abtinz.avaai.files/result/<name>).
 */
public class AvaFileProvider extends ContentProvider {

    private static File sharedFile = null;
    private static String sharedMime = "text/markdown";

    public static void setShared(File f, String mime) {
        sharedFile = f;
        sharedMime = mime == null ? "text/markdown" : mime;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (sharedFile == null || !sharedFile.exists()) {
            throw new FileNotFoundException("no shared result file");
        }
        return ParcelFileDescriptor.open(sharedFile,
                ParcelFileDescriptor.parseMode(mode == null ? "r" : mode));
    }

    @Override
    public String getType(Uri uri) {
        return sharedMime;
    }

    @Override
    public Cursor query(Uri uri, String[] p, String sel, String[] args, String sort) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
