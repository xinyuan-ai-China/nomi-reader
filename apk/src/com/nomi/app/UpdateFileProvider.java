package com.nomi.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/**
 * Minimal read-only ContentProvider that exposes the downloaded update APK to the system installer via a
 * content:// URI (Android 7+ forbids file:// URIs across apps). Authority: com.nomi.app.updates.
 */
public final class UpdateFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.nomi.app.updates";
    public static final String APK_MIME = "application/vnd.android.package-archive";

    /** content://com.nomi.app.updates/apk/<file name> for a file inside UpdateDownloader.updatesDir(). */
    public static Uri uriFor(Context c, File file) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("apk").appendPath(file.getName()).build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return APK_MIME;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        List<String> segs = uri == null ? null : uri.getPathSegments();
        String name = segs != null && segs.size() >= 2 ? segs.get(1) : null;
        if (name == null || name.length() == 0 || name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new FileNotFoundException("bad update file name");
        }
        Context c = getContext();
        if (c == null) {
            throw new FileNotFoundException("no context");
        }
        File dir = UpdateDownloader.updatesDir(c);
        File f = new File(dir, name);
        try {
            String dirPath = dir.getCanonicalPath();
            String filePath = f.getCanonicalPath();
            if (!filePath.startsWith(dirPath + File.separator)) {
                throw new FileNotFoundException("outside updates dir");
            }
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        if (!f.exists() || !f.isFile()) {
            throw new FileNotFoundException(name);
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }
}
