package com.jon.edroid.provider;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;

/** Serves library APKs/zips to the system installer via content:// URIs.
 *  Hand-written instead of AndroidX FileProvider (zero dependencies).
 *  URI shape: content://com.jon.edroid.files/apks/<fileName> (or zips/, logs/). */
public class ApkFileProvider extends ContentProvider {
    public static Uri uriFor(String kind, String fileName) {
        return new Uri.Builder().scheme("content").authority("com.jon.edroid.files")
                .appendPath(kind).appendPath(fileName).build();
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("no context");
        java.util.List<String> seg = uri.getPathSegments();
        if (seg.size() != 2) throw new FileNotFoundException("bad uri " + uri);
        String kind = seg.get(0);
        if (!kind.equals("apks") && !kind.equals("zips") && !kind.equals("logs"))
            throw new FileNotFoundException("bad kind " + kind);
        File base = new File(getContext().getFilesDir(), kind);
        File f = new File(base, seg.get(1));
        try {
            String basePath = base.getCanonicalPath();
            String path = f.getCanonicalPath();
            if (!path.startsWith(basePath + File.separator))
                throw new FileNotFoundException("path escapes library");
        } catch (IOException e) { throw new FileNotFoundException(e.toString()); }
        if (!f.isFile()) throw new FileNotFoundException("not found: " + uri);
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name != null && name.toLowerCase().endsWith(".apk"))
            return "application/vnd.android.package-archive";
        if (name != null && name.toLowerCase().endsWith(".zip")) return "application/zip";
        if (name != null && name.toLowerCase().endsWith(".jsonl"))
            return "application/x-ndjson";
        return "application/octet-stream";
    }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor c = new MatrixCursor(new String[]{"_display_name", "_size"});
        try {
            File f = resolve(uri);
            c.addRow(new Object[]{f.getName(), f.length()});
        } catch (FileNotFoundException ignored) {}
        return c;
    }

    @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
}
