package com.jon.edroid.provider;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;

/** R30 log shim: the ONLY logging surface eDroid manager still owns.
 *  eDroid Logger (separate APK, same signing key) pulls fresh logs
 *  through here at bug-report send time. Guarded by the signature-level
 *  permission com.jon.edroid.permission.READ_LOGS, so only apps signed
 *  with Jon's key can read — no other app, no storage permission.
 *    content://com.jon.edroid.logs/meta   query: app_version, version_code,
 *                                         events_bytes, log_bytes
 *    content://com.jon.edroid.logs/events openFile: events.jsonl (raw
 *                                         edroid.log/1 event lines)
 *    content://com.jon.edroid.logs/text   openFile: human edroid.log */
public class LogProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    private File fileFor(Uri uri) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("no context");
        java.util.List<String> seg = uri.getPathSegments();
        if (seg.size() != 1) throw new FileNotFoundException("bad uri " + uri);
        String kind = seg.get(0);
        if (kind.equals("events"))
            return new File(getContext().getFilesDir(), "events.jsonl");
        if (kind.equals("text"))
            return new File(getContext().getFilesDir(), "edroid.log");
        throw new FileNotFoundException("bad kind " + kind);
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = fileFor(uri);
        if (!f.isFile()) {
            // No events yet is a valid empty log, not an error.
            try {
                File tmp = new File(getContext().getCacheDir(), "empty.jsonl");
                if (!tmp.exists()) new FileOutputStream(tmp).close();
                f = tmp;
            } catch (IOException e) {
                throw new FileNotFoundException(e.toString());
            }
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor c = new MatrixCursor(new String[]{
                "app_version", "version_code", "events_bytes", "log_bytes"});
        String version = "";
        long code = 0;
        try {
            android.content.pm.PackageInfo pi = getContext().getPackageManager()
                    .getPackageInfo(getContext().getPackageName(), 0);
            version = pi.versionName == null ? "" : pi.versionName;
            code = pi.getLongVersionCode();
        } catch (Exception ignored) {}
        File events = new File(getContext().getFilesDir(), "events.jsonl");
        File text = new File(getContext().getFilesDir(), "edroid.log");
        c.addRow(new Object[]{version, code,
                events.isFile() ? events.length() : 0L,
                text.isFile() ? text.length() : 0L});
        return c;
    }

    @Override public String getType(Uri uri) { return "application/x-ndjson"; }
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
