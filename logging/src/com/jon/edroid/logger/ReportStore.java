package com.jon.edroid.logger;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import com.jon.edroid.json.Json;
import com.jon.edroid.logging.BugReport;
import com.jon.edroid.logging.BundleBuilder;
import com.jon.edroid.logging.LoggingConfig;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** On-device storage for Logger: report drafts (report.json + media in
 *  files/reports/<id>/), cached logging config, bundles, own tiny log.
 *  All app-private; sharing goes through BundleProvider / MediaStore. */
public final class ReportStore {
    public static final String VERSION = "1.0.0";
    public static final int VERSION_CODE = 1;
    private final Context ctx;

    public ReportStore(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    public File reportsDir() { return mkdir(new File(ctx.getFilesDir(), "reports")); }
    public File reportDir(String id) { return mkdir(new File(reportsDir(), id)); }
    public File bundlesDir() { return mkdir(new File(ctx.getFilesDir(), "bundles")); }
    public File updatesDir() { return mkdir(new File(ctx.getFilesDir(), "updates")); }
    private static File mkdir(File f) { f.mkdirs(); return f; }

    public synchronized void log(String msg) {
        try {
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date());
            Writer w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(
                    new File(ctx.getFilesDir(), "logger.log"), true), "UTF-8"));
            try { w.write(ts + " " + msg + "\n"); } finally { w.close(); }
        } catch (Exception ignored) {}
    }

    public Map<String, Object> deviceInfo() {
        Map<String, Object> d = new LinkedHashMap<String, Object>();
        d.put("manufacturer", Build.MANUFACTURER);
        d.put("model", Build.MODEL);
        d.put("android", Build.VERSION.RELEASE);
        d.put("sdk", Build.VERSION.SDK_INT);
        d.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "");
        return d;
    }

    public BugReport create(String app) {
        BugReport r = new BugReport();
        r.id = BugReport.newId(System.currentTimeMillis());
        r.createdAtMs = System.currentTimeMillis();
        r.app = app == null ? "" : app;
        r.loggerVersion = VERSION;
        r.configVersion = config().version;
        r.device = deviceInfo();
        save(r);
        return r;
    }

    public void save(BugReport r) {
        try {
            BundleBuilder.writeText(new File(reportDir(r.id), "report.json"),
                    Json.write(r.toJson()) + "\n");
        } catch (Exception e) { log("save failed " + r.id + ": " + e); }
    }

    public BugReport load(String id) {
        try {
            File f = new File(new File(reportsDir(), id), "report.json");
            if (!f.isFile()) return null;
            return BugReport.fromJson(BundleBuilder.readText(f));
        } catch (Exception e) { log("load failed " + id + ": " + e); return null; }
    }

    public List<BugReport> list() {
        List<BugReport> out = new ArrayList<BugReport>();
        File[] dirs = reportsDir().listFiles();
        if (dirs != null) for (File d : dirs) {
            if (!d.isDirectory()) continue;
            BugReport r = load(d.getName());
            if (r != null) out.add(r);
        }
        Collections.sort(out, new Comparator<BugReport>() {
            public int compare(BugReport a, BugReport b) {
                return Long.compare(b.createdAtMs, a.createdAtMs);
            }
        });
        return out;
    }

    public void delete(BugReport r) {
        deleteTree(new File(reportsDir(), r.id));
    }

    static void deleteTree(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }

    /** Copy a stream into the report as media; fills size/sha/dims. */
    public BugReport.Media addMedia(BugReport r, InputStream in, String kind,
                                    String mime, String ext) throws IOException {
        String stamp = new SimpleDateFormat("HHmmss", Locale.US).format(new Date());
        String base = kind + "-" + stamp + "-"
                + UUID.randomUUID().toString().substring(0, 4);
        String name = base + (ext == null || ext.isEmpty() ? "" : "." + ext);
        File out = new File(reportDir(r.id), name);
        OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 65536);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } finally { os.close(); }
        return registerMedia(r, out, kind, mime);
    }

    /** Register a file already inside the report dir (capture output). */
    public BugReport.Media registerMedia(BugReport r, File f, String kind,
                                         String mime) throws IOException {
        BugReport.Media m = new BugReport.Media();
        m.fileName = f.getName();
        m.kind = kind;
        m.mime = mime == null || mime.isEmpty() ? guessMime(f.getName()) : mime;
        m.size = f.length();
        m.sha256 = BugReport.sha256(f);
        m.capturedAtMs = System.currentTimeMillis();
        if (m.mime.startsWith("image/")) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                m.width = o.outWidth; m.height = o.outHeight;
            } catch (Exception ignored) {}
        } else if (m.mime.startsWith("video/")) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(f.getAbsolutePath());
                String dur = mmr.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (dur != null) m.durationMs = Long.parseLong(dur);
                String w = mmr.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = mmr.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                if (w != null) m.width = Integer.parseInt(w);
                if (h != null) m.height = Integer.parseInt(h);
            } catch (Exception ignored) {
            } finally { try { mmr.release(); } catch (Exception ignored) {} }
        }
        r.media.add(m);
        save(r);
        return m;
    }

    public void removeMedia(BugReport r, BugReport.Media m) {
        new File(reportDir(r.id), m.fileName).delete();
        r.media.remove(m);
        save(r);
    }

    public static String guessMime(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".txt") || n.endsWith(".log")) return "text/plain";
        if (n.endsWith(".jsonl")) return "application/x-ndjson";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".apk")) return "application/vnd.android.package-archive";
        return "application/octet-stream";
    }

    public static String extFor(String mime, String displayName) {
        if (displayName != null) {
            int dot = displayName.lastIndexOf('.');
            if (dot > 0 && dot < displayName.length() - 1) {
                String e = displayName.substring(dot + 1).toLowerCase(Locale.US);
                if (e.matches("[a-z0-9]{1,5}")) return e;
            }
        }
        if (mime == null) return "bin";
        if (mime.equals("image/jpeg")) return "jpg";
        if (mime.equals("image/png")) return "png";
        if (mime.equals("image/webp")) return "webp";
        if (mime.equals("video/mp4")) return "mp4";
        if (mime.equals("video/webm")) return "webm";
        if (mime.equals("text/plain")) return "txt";
        return "bin";
    }

    // ---- logging config cache (hot-updatable layer) ----

    private File configFile() { return new File(ctx.getFilesDir(), "logging-config.json"); }

    public LoggingConfig config() {
        try {
            File f = configFile();
            if (f.isFile()) return LoggingConfig.parse(BundleBuilder.readText(f));
        } catch (Exception e) { log("cached config bad, using bundled: " + e); }
        return new LoggingConfig();
    }

    public void saveConfig(String jsonText) throws IOException {
        LoggingConfig.parse(jsonText); // validate before caching
        BundleBuilder.writeText(configFile(), jsonText);
    }
}
