package com.jon.edroid.logging;

import com.jon.edroid.json.Json;
import java.io.*;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;

/** One bug report draft (R30): Jon is reporter + developer; media are
 *  screenshots/recordings/attachments stored next to report.json in the
 *  report's own directory. Pure Java, JVM-testable. */
public final class BugReport {
    public String id = "";
    public long createdAtMs = System.currentTimeMillis();
    public String reporter = "Jon";
    public String app = "";
    public String title = "";
    public String severity = "major";
    public String what = "";
    public String expected = "";
    public String steps = "";
    public String loggerVersion = "";
    public int configVersion = 1;
    public Map<String, Object> device = new LinkedHashMap<String, Object>();
    public List<Media> media = new ArrayList<Media>();
    public boolean sent = false;
    public long sentAtMs = 0;

    public static final class Media {
        public String fileName = "";   // inside the report directory
        public String kind = "attachment"; // screenshot|recording|attachment
        public String mime = "application/octet-stream";
        public long size = 0;
        public String sha256 = "";
        public long capturedAtMs = 0;
        public int width = 0, height = 0;
        public long durationMs = 0;

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("file", fileName);
            m.put("kind", kind);
            m.put("mime", mime);
            m.put("size", size);
            m.put("sha256", sha256);
            m.put("captured_at", iso(capturedAtMs));
            if (width > 0) m.put("width", width);
            if (height > 0) m.put("height", height);
            if (durationMs > 0) m.put("duration_ms", durationMs);
            return m;
        }
        public static Media fromJson(Map<String, Object> m) {
            Media x = new Media();
            x.fileName = Json.asString(m.get("file"));
            x.kind = Json.asString(m.get("kind"));
            if (x.kind.isEmpty()) x.kind = "attachment";
            x.mime = Json.asString(m.get("mime"));
            x.size = Json.asLong(m.get("size"));
            x.sha256 = Json.asString(m.get("sha256"));
            x.width = (int) Json.asLong(m.get("width"));
            x.height = (int) Json.asLong(m.get("height"));
            x.durationMs = Json.asLong(m.get("duration_ms"));
            return x;
        }
    }

    public static String iso(long ms) {
        if (ms <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US)
                .format(new Date(ms));
    }

    public static String newId(long nowMs) {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date(nowMs))
                + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    /** Filesystem/share-safe slug from title (or app), max 40 chars. */
    public String slug() {
        String base = !title.trim().isEmpty() ? title : app;
        String s = base.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (s.length() > 40) s = s.substring(0, 40).replaceAll("-+$", "");
        return s.isEmpty() ? "bug" : s;
    }

    public String bundleFileName() {
        return "bug-report-" + id + "-" + slug() + ".zip";
    }

    public long mediaBytes() {
        long n = 0;
        for (Media m : media) n += m.size;
        return n;
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("schema", "edroid.bug-draft/1");
        m.put("id", id);
        m.put("created_at", iso(createdAtMs));
        m.put("created_at_ms", createdAtMs);
        m.put("reporter", reporter);
        m.put("app", app);
        m.put("title", title);
        m.put("severity", severity);
        m.put("what", what);
        m.put("expected", expected);
        m.put("steps", steps);
        m.put("logger_version", loggerVersion);
        m.put("config_version", configVersion);
        m.put("device", device);
        List<Object> ms = new ArrayList<Object>();
        for (Media x : media) ms.add(x.toJson());
        m.put("media", ms);
        m.put("sent", sent);
        if (sentAtMs > 0) m.put("sent_at", iso(sentAtMs));
        return m;
    }

    public static BugReport fromJson(String text) throws IOException {
        Map<String, Object> m = Json.asMap(Json.parse(text));
        if (m == null) throw new IOException("bad report.json");
        BugReport r = new BugReport();
        r.id = Json.asString(m.get("id"));
        r.createdAtMs = Json.asLong(m.get("created_at_ms"));
        r.reporter = Json.asString(m.get("reporter"));
        if (r.reporter.isEmpty()) r.reporter = "Jon";
        r.app = Json.asString(m.get("app"));
        r.title = Json.asString(m.get("title"));
        r.severity = Json.asString(m.get("severity"));
        if (r.severity.isEmpty()) r.severity = "major";
        r.what = Json.asString(m.get("what"));
        r.expected = Json.asString(m.get("expected"));
        r.steps = Json.asString(m.get("steps"));
        r.loggerVersion = Json.asString(m.get("logger_version"));
        r.configVersion = (int) Json.asLong(m.get("config_version"));
        Map<String, Object> d = Json.asMap(m.get("device"));
        if (d != null) r.device = d;
        for (Object o : Json.asList(m.get("media"))) {
            Map<String, Object> mm = Json.asMap(o);
            if (mm != null) r.media.add(Media.fromJson(mm));
        }
        r.sent = Boolean.TRUE.equals(m.get("sent"));
        return r;
    }

    /** Human-readable report.md inside the bundle. Agent reads this first. */
    public String markdown(LoggingConfig cfg) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Bug report: ")
          .append(title.trim().isEmpty() ? "(untitled — see media/logs)" : title.trim())
          .append("\n\n");
        sb.append("- Reporter: ").append(reporter).append(" (user + developer)\n");
        sb.append("- App: ").append(app.isEmpty() ? "(unspecified)" : app).append("\n");
        sb.append("- Severity: ").append(severity).append("\n");
        sb.append("- Reported: ").append(iso(createdAtMs)).append("\n");
        sb.append("- Report id: ").append(id).append("\n");
        sb.append("- Logger: eDroid Logger ").append(loggerVersion)
          .append(", logging config v").append(configVersion).append("\n");
        if (cfg == null || cfg.includeDevice) {
            if (!device.isEmpty()) {
                sb.append("- Device:");
                for (Map.Entry<String, Object> e : device.entrySet())
                    sb.append(" ").append(e.getKey()).append("=")
                      .append(String.valueOf(e.getValue())).append(";");
                sb.append("\n");
            }
        }
        sb.append("\n## What happened\n\n")
          .append(what.trim().isEmpty() ? "(not described — see media + logs)" : what.trim())
          .append("\n\n## Expected\n\n")
          .append(expected.trim().isEmpty() ? "(not described)" : expected.trim())
          .append("\n\n## Steps to reproduce\n\n")
          .append(steps.trim().isEmpty() ? "(not described)" : steps.trim())
          .append("\n\n## Media\n\n");
        if (media.isEmpty()) sb.append("(none attached)\n");
        int i = 1;
        for (Media m : media) {
            sb.append(i++).append(". `media/").append(m.fileName).append("` — ")
              .append(m.kind).append(", ").append(m.mime).append(", ")
              .append(m.size).append(" B");
            if (m.width > 0) sb.append(", ").append(m.width).append("x").append(m.height);
            if (m.durationMs > 0)
                sb.append(", ").append(String.format(Locale.US, "%.1f", m.durationMs / 1000.0))
                  .append(" s");
            sb.append("\n");
        }
        sb.append("\n## Logs\n\n")
          .append("`logs/edroid-logs.jsonl` (schema edroid.log/1) was pulled fresh "
                  + "from eDroid at send time, when available. See manifest.json "
                  + "for counts, checksums and exactly what is in this bundle.\n");
        String out = sb.toString();
        return cfg == null ? out : cfg.redact(out);
    }

    public static String sha256(File f) throws IOException {
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IOException(e); }
        InputStream in = new BufferedInputStream(new FileInputStream(f), 65536);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally { in.close(); }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    public static String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(bytes))
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }
}
