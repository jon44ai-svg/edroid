package com.jon.edroid.store;

import android.content.Context;
import com.jon.edroid.json.Json;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Persistent app log in app-private storage, rotated at ~1 MB (one previous
 *  file kept). Every entry is written twice:
 *   - edroid.log   human-readable lines for the Logs tab
 *   - events.jsonl structured events, one JSON object per line, exported
 *                  verbatim by LogExport in the edroid.log/1 schema
 *  File core is JVM-testable. Logging must never crash the app. */
public class LogStore {
    public static final long MAX_BYTES = 1024 * 1024;
    private final File file;
    private final File eventsFile;
    private static LogStore instance;
    private static final String SESSION =
            UUID.randomUUID().toString().substring(0, 8);
    private long seq = 0;

    public LogStore(File file) {
        this.file = file;
        this.eventsFile = new File(file.getParentFile(), "events.jsonl");
    }

    public static synchronized void init(Context ctx) {
        if (instance == null)
            instance = new LogStore(new File(ctx.getFilesDir(), "edroid.log"));
    }
    public static LogStore get() { return instance; }
    public File file() { return file; }
    public File eventsFile() { return eventsFile; }
    public static String session() { return SESSION; }

    public static String isoNow() {
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US)
                .format(new Date());
    }

    public void log(String tag, String msg) {
        log("error".equals(tag) ? "error" : "info", tag, msg, null);
    }

    public void log(String level, String tag, String msg) {
        log(level, tag, msg, null);
    }

    public synchronized void log(String level, String tag, String msg,
                                 Map<String, Object> data) {
        try {
            if (file.exists() && file.length() > MAX_BYTES) rotate(file);
            if (eventsFile.exists() && eventsFile.length() > MAX_BYTES)
                rotate(eventsFile);
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date());
            append(file, ts + " [" + tag + "] " + msg + "\n");

            Map<String, Object> ev = new LinkedHashMap<String, Object>();
            ev.put("type", "event");
            ev.put("ts", isoNow());
            ev.put("seq", ++seq);
            ev.put("session", SESSION);
            ev.put("level", level);
            ev.put("cat", tag);
            ev.put("msg", msg);
            if (data != null && !data.isEmpty()) ev.put("data", data);
            append(eventsFile, Json.write(ev) + "\n");
        } catch (Exception ignored) { /* logging must never crash the app */ }
    }

    private static void append(File f, String s) throws IOException {
        Writer w = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(f, true), "UTF-8"));
        try { w.write(s); } finally { w.close(); }
    }

    private void rotate(File f) {
        File old = new File(f.getParentFile(), f.getName() + ".1");
        if (old.exists()) old.delete();
        f.renameTo(old);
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

    /** R24: structured events (JSONL) for the timeline viewer, tail-capped. */
    public synchronized String eventsText(int maxBytes) {
        try {
            if (!eventsFile.exists()) return "";
            long len = eventsFile.length();
            long skip = Math.max(0, len - maxBytes);
            InputStream in = new BufferedInputStream(new FileInputStream(eventsFile));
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
                    if (nl >= 0) s = s.substring(nl + 1);
                }
                return s;
            } finally { in.close(); }
        } catch (Exception e) { return ""; }
    }

    public synchronized void clear() {
        try { new FileOutputStream(file).close(); } catch (Exception ignored) {}
        try { new FileOutputStream(eventsFile).close(); } catch (Exception ignored) {}
        log("log", "cleared");
    }
}
