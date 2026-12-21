package com.jon.edroid.store;

import android.content.*;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.*;

/** Copies files into the public Downloads/ApkManager folder via MediaStore.
 *  Permission-free on API 29+ for files the app itself inserts. Termux reads
 *  them at ~/storage/downloads/ApkManager/... */
public final class Downloads {
    private Downloads() {}
    public static final String REL_BASE = "Download/ApkManager";

    /** subdir: "", "apks", "zips", "logs". Returns the content Uri. */
    public static Uri copyIn(Context ctx, File src, String subdir, String mime) throws IOException {
        String rel = REL_BASE + (subdir == null || subdir.isEmpty() ? "" : "/" + subdir);
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, src.getName());
        cv.put(MediaStore.Downloads.MIME_TYPE, mime);
        cv.put(MediaStore.Downloads.RELATIVE_PATH, rel);
        cv.put(MediaStore.Downloads.IS_PENDING, 1);
        ContentResolver cr = ctx.getContentResolver();
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new IOException("MediaStore insert failed for " + src.getName());
        try {
            OutputStream out = cr.openOutputStream(uri);
            if (out == null) throw new IOException("cannot open " + uri);
            try {
                InputStream in = new BufferedInputStream(new FileInputStream(src), 65536);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                } finally { in.close(); }
            } finally { out.close(); }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            return uri;
        } catch (IOException e) {
            cr.delete(uri, null, null);
            throw e;
        }
    }
}
