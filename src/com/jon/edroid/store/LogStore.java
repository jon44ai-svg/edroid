package com.jon.edroid.store;

import android.content.Context;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Persistent app log: timestamped lines in app-private storage, rotated at
 *  ~1 MB (one previous file kept). File core is JVM-testable. */
public class LogStore {
    public static final long MAX_BYTES = 1024 * 1024;
    private final File file;
    private static LogStore instance;

    public LogStore(File file) { this.file = file; }

    public static synchronized void init(Context ctx) {
        if (instance == null)
            instance = new LogStore(new File(ctx.getFilesDir(), "edroid.log"));
    }
    public static LogStore get() { return instance; }
    public File file() { return file; }

    public synchronized void log(String tag, String msg) {
        try {
            if (file.exists() && file.length() > MAX_BYTES) rotate();
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            Writer w = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(file, true), "UTF-8"));
            try {
                w.write(ts + " [" + tag + "] " + msg + "\n");
            } finally { w.close(); }
        } catch (Exception ignored) { /* logging must never crash the app */ }
    }

    private void rotate() {
        File old = new File(file.getParentFile(), file.getName() + ".1");
        if (old.exists()) old.delete();
        file.renameTo(old);
    }

    public synchronized String tail(int maxBytes) {
        try {
            if (!file.exists()) return "(log is empty)";
            long len = file.length();
            long skip = Math.max(0, len - maxBytes);
            InputStream in = new BufferedInputStream(new FileInputStream(file));
            try {
                long skipped = 0;
                while (skipped < skip) {
                    long n = in.skip(skip - skipped);
                    if (n <= 0) break;
                    skipped += n;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                String s = out.toString("UTF-8");
                if (skip > 0) {
                    int nl = s.indexOf('\n');
                    if (nl >= 0) s = "…(truncated)…\n" + s.substring(nl + 1);
                }
                return s;
            } finally { in.close(); }
        } catch (Exception e) { return "(cannot read log: " + e + ")"; }
    }

    public synchronized void clear() {
        try { new FileOutputStream(file).close(); } catch (Exception ignored) {}
        log("log", "cleared");
    }
}
