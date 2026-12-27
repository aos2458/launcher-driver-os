package com.rustcar.phonebridge;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Zero-dependency read-only ContentProvider that exposes ONLY the SHA-256 verified OTA APK
 * from app-private cache (`cacheDir/ota/update.apk`) to Android PackageInstaller (API 25-36).
 */
public final class OtaApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.rustcar.phonebridge.ota.provider";
    public static final String APK_PATH_SEGMENT = "update.apk";
    public static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String[] DEFAULT_COLS = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};

    public static Uri getUpdateApkUri() {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(APK_PATH_SEGMENT)
                .build();
    }

    public static File getUpdateApkFile(Context ctx) {
        return new File(new File(ctx.getCacheDir(), "ota"), APK_PATH_SEGMENT);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return isAllowedUri(uri) ? APK_MIME : null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        if (!isAllowedUri(uri)) return null;
        File apk = resolveVerifiedApkFile();
        if (apk == null || !apk.isFile()) return null;

        String[] cols = (projection != null && projection.length > 0) ? projection : DEFAULT_COLS;
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = "DriveOS-Phone-Bridge-Update.apk";
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = apk.length();
            } else {
                row[i] = null;
            }
        }
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!isAllowedUri(uri)) {
            throw new FileNotFoundException("Disallowed OTA URI");
        }
        if (mode != null && !"r".equals(mode)) {
            throw new SecurityException("Read-only OTA provider");
        }
        File apk = resolveVerifiedApkFile();
        if (apk == null || !apk.isFile()) {
            throw new FileNotFoundException("Verified OTA APK not found");
        }
        return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only");
    }

    private static boolean isAllowedUri(Uri uri) {
        if (uri == null || !AUTHORITY.equals(uri.getAuthority())) return false;
        String path = uri.getPath();
        return ("/" + APK_PATH_SEGMENT).equals(path);
    }

    private File resolveVerifiedApkFile() {
        Context ctx = getContext();
        if (ctx == null) return null;
        try {
            File otaRoot = new File(ctx.getCacheDir(), "ota").getCanonicalFile();
            File target = new File(otaRoot, APK_PATH_SEGMENT).getCanonicalFile();
            if (!target.getParentFile().equals(otaRoot)) {
                return null;
            }
            return target;
        } catch (IOException ignored) {
            return null;
        }
    }
}
