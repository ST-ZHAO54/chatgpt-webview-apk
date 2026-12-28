package com.local.chatgptweb;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Minimal, dependency-free ContentProvider that safely exposes temporary camera
 * capture files stored inside {@code cacheDir/camera_captures/} to camera intents.
 */
public final class CacheFileProvider extends ContentProvider {

    private static final String SUBDIR = "camera_captures";
    private static final String[] DEFAULT_PROJECTION = {
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE
    };

    public static Uri getUriForCaptureFile(Context context, File file) {
        String authority = context.getPackageName() + ".fileprovider";
        return new Uri.Builder()
                .scheme("content")
                .authority(authority)
                .appendPath(SUBDIR)
                .appendPath(file.getName())
                .build();
    }

    public static File getCaptureDirectory(Context context) {
        File dir = new File(context.getCacheDir(), SUBDIR);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private File resolveFile(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException("Provider context unavailable");
        }
        java.util.List<String> segments = uri.getPathSegments();
        if (segments == null || segments.size() != 2 || !SUBDIR.equals(segments.get(0))) {
            throw new FileNotFoundException("Invalid capture path: " + uri);
        }
        String fileName = segments.get(1);
        if (fileName == null || fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            throw new FileNotFoundException("Unsafe file name: " + uri);
        }
        File baseDir = getCaptureDirectory(context);
        File target = new File(baseDir, fileName);
        try {
            String baseCanonical = baseDir.getCanonicalPath() + File.separator;
            String targetCanonical = target.getCanonicalPath();
            if (!targetCanonical.startsWith(baseCanonical)) {
                throw new FileNotFoundException("Path escapes capture directory");
            }
        } catch (IOException e) {
            throw new FileNotFoundException("Unable to resolve file: " + e.getMessage());
        }
        return target;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolveFile(uri);
        } catch (FileNotFoundException e) {
            return new MatrixCursor(DEFAULT_PROJECTION, 0);
        }
        String[] cols = (projection != null && projection.length > 0) ? projection : DEFAULT_PROJECTION;
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = file.length();
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        String ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString());
        if (ext != null && !ext.isEmpty()) {
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase());
            if (mime != null) {
                return mime;
            }
        }
        return "image/jpeg";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolveFile(uri);
        int fileMode = ParcelFileDescriptor.parseMode(mode);
        return ParcelFileDescriptor.open(file, fileMode);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("No external inserts");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        try {
            File file = resolveFile(uri);
            return file.delete() ? 1 : 0;
        } catch (FileNotFoundException e) {
            return 0;
        }
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("No external updates");
    }
}
