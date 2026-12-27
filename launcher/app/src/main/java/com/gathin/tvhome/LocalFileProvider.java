package com.gathin.tvhome;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

/**
 * Lightweight read-only ContentProvider serving files uploaded from phone via Web Remote
 * so Android TV can open APKs, videos, audio, and photos with FLAG_GRANT_READ_URI_PERMISSION
 * (zero FileUriExposedException on Android 10+).
 */
public final class LocalFileProvider extends ContentProvider {
    static final String AUTHORITY = "com.gathin.tvhome.files";

    static Uri uriFor(File f) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(f.getName())
                .build();
    }

    static String mimeFor(String name) {
        String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (low.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (low.endsWith(".mp4") || low.endsWith(".mkv") || low.endsWith(".webm") || low.endsWith(".m4v") || low.endsWith(".avi")) return "video/*";
        if (low.endsWith(".mp3") || low.endsWith(".m4a") || low.endsWith(".flac") || low.endsWith(".ogg")) return "audio/*";
        if (low.endsWith(".jpg") || low.endsWith(".jpeg")) return "image/jpeg";
        if (low.endsWith(".png")) return "image/png";
        if (low.endsWith(".gif")) return "image/gif";
        if (low.endsWith(".webp")) return "image/webp";
        if (low.endsWith(".pdf")) return "application/pdf";
        if (low.endsWith(".m3u") || low.endsWith(".m3u8")) return "audio/x-mpegurl";
        int dot = low.lastIndexOf('.');
        if (dot > 0 && dot + 1 < low.length()) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(low.substring(dot + 1));
            if (m != null) return m;
        }
        return "*/*";
    }

    private File resolve(Uri uri) {
        if (getContext() == null || uri == null) return null;
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("..")) return null;
        File dir = TvWebRemoteServer.uploadDir(getContext());
        File f = new File(dir, name);
        return f.exists() && f.isFile() ? f : null;
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null) throw new FileNotFoundException("Not found: " + uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        File f = resolve(uri);
        return f != null ? mimeFor(f.getName()) : "*/*";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f = resolve(uri);
        if (f == null) return null;
        String[] cols = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor mc = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
        }
        mc.addRow(row);
        return mc;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
