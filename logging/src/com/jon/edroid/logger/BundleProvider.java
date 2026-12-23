package com.jon.edroid.logger;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;

/** Serves bundle zips + update APKs to the share sheet / installer via
 *  content:// URIs. Hand-written, zero dependencies (same pattern as
 *  eDroid's ApkFileProvider). URI: .../bundles/<file> or .../updates/<file>. */
public class BundleProvider extends ContentProvider {
    public static Uri uriFor(String kind, String fileName) {
        return new Uri.Builder().scheme("content")
                .authority("com.jon.edroid.logger.files")
                .appendPath(kind).appendPath(fileName).build();
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("no context");
        java.util.List<String> seg = uri.getPathSegments();
        if (seg.size() != 2) throw new FileNotFoundException("bad uri " + uri);
        String kind = seg.get(0);
        if (!kind.equals("bundles") && !kind.equals("updates"))
            throw new FileNotFoundException("bad kind " + kind);
        File base = new File(getContext().getFilesDir(), kind);
        File f = new File(base, seg.get(1));
        try {
            if (!f.getCanonicalPath().startsWith(base.getCanonicalPath() + File.separator))
                throw new FileNotFoundException("path escapes store");
        } catch (IOException e) { throw new FileNotFoundException(e.toString()); }
        if (!f.isFile()) throw new FileNotFoundException("not found: " + uri);
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(resolve(uri),
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        return name == null ? "application/octet-stream" : ReportStore.guessMime(name);
    }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor c = new MatrixCursor(new String[]{"_display_name", "_size"});
        try {
            File f = resolve(uri);
            c.addRow(new Object[]{f.getName(), f.length()});
        } catch (FileNotFoundException ignored) {}
        return c;
    }

    @Override public Uri insert(Uri uri, ContentValues v) {
        throw new UnsupportedOperationException();
    }
    @Override public int delete(Uri uri, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
}
