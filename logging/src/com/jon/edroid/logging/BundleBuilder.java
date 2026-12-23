package com.jon.edroid.logging;

import com.jon.edroid.json.Json;
import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Aggregates a bug report into the single zip Jon sends his agent (R30):
 *    manifest.json          schema edroid.bug/1, checksums, counts
 *    report.md              human/agent-readable report
 *    media/NNN-<file>       screenshots + recordings + attachments
 *    logs/edroid-logs.jsonl fresh edroid.log/1 export (when available)
 *  Text entries are redacted with the logging config; media bytes are
 *  copied verbatim. Pure Java, JVM-testable. */
public final class BundleBuilder {
    private BundleBuilder() {}
    public static final String SCHEMA = "edroid.bug/1";

    public static final class Result {
        public File file;
        public int entries = 0;
        public long bytes = 0;
        public int logEvents = 0, logErrors = 0;
        public boolean logsIncluded = false;
        public Map<String, Object> manifest;
    }

    public static Result build(BugReport report, File reportDir, File logsJsonl,
                               LoggingConfig cfg, File outZip) throws IOException {
        if (cfg == null) cfg = new LoggingConfig();
        long maxBytes = (long) cfg.maxMediaMb * 1024L * 1024L;
        if (report.mediaBytes() > maxBytes)
            throw new IOException("media is " + (report.mediaBytes() / 1048576)
                    + " MB, over the " + cfg.maxMediaMb
                    + " MB bundle cap (logging config) — remove a recording "
                    + "or raise bundle.max_media_mb");

        List<Map<String, Object>> files = new ArrayList<Map<String, Object>>();
        Result res = new Result();
        res.file = outZip;
        if (outZip.getParentFile() != null) outZip.getParentFile().mkdirs();

        // Prepare text payloads first so manifest checksums are exact.
        byte[] reportMd = report.markdown(cfg).getBytes("UTF-8");
        byte[] logsBytes = null;
        if (cfg.includeEdroidLogs && logsJsonl != null && logsJsonl.isFile()
                && logsJsonl.length() > 0) {
            String text = readText(logsJsonl);
            for (String line : text.split("\n")) {
                if (line.contains("\"type\":\"event\"")) res.logEvents++;
                if (line.contains("\"level\":\"error\"")) res.logErrors++;
            }
            logsBytes = cfg.redact(text).getBytes("UTF-8");
            res.logsIncluded = true;
        }

        List<File> mediaFiles = new ArrayList<File>();
        List<String> mediaPaths = new ArrayList<String>();
        int idx = 1;
        for (BugReport.Media m : report.media) {
            File f = new File(reportDir, m.fileName);
            if (!f.isFile()) continue; // missing media is noted in manifest below
            String path = String.format(Locale.US, "media/%03d-%s", idx++, m.fileName);
            mediaFiles.add(f);
            mediaPaths.add(path);
            Map<String, Object> e = new LinkedHashMap<String, Object>();
            e.put("path", path);
            e.put("kind", m.kind);
            e.put("mime", m.mime);
            e.put("size", f.length());
            e.put("sha256", BugReport.sha256(f));
            if (m.width > 0) e.put("width", m.width);
            if (m.height > 0) e.put("height", m.height);
            if (m.durationMs > 0) e.put("duration_ms", m.durationMs);
            files.add(e);
        }

        Map<String, Object> manifest = new LinkedHashMap<String, Object>();
        manifest.put("schema", SCHEMA);
        manifest.put("generated_at", BugReport.iso(System.currentTimeMillis()));
        manifest.put("report_id", report.id);
        manifest.put("reporter", report.reporter);
        manifest.put("app", report.app);
        manifest.put("title", cfg.redact(report.title));
        manifest.put("severity", report.severity);
        manifest.put("created_at", BugReport.iso(report.createdAtMs));
        manifest.put("logger_version", report.loggerVersion);
        manifest.put("config_version", cfg.version);
        if (cfg.includeDevice) manifest.put("device", report.device);
        Map<String, Object> logs = new LinkedHashMap<String, Object>();
        logs.put("included", res.logsIncluded);
        logs.put("schema", "edroid.log/1");
        logs.put("path", res.logsIncluded ? "logs/edroid-logs.jsonl" : "");
        logs.put("events", res.logEvents);
        logs.put("errors", res.logErrors);
        if (!res.logsIncluded)
            logs.put("note", cfg.includeEdroidLogs
                    ? "eDroid logs unavailable (eDroid not installed, too old, "
                      + "or provider denied) — media/report still complete"
                    : "disabled by logging config");
        manifest.put("logs", logs);

        List<Map<String, Object>> all = new ArrayList<Map<String, Object>>();
        all.add(entry("report.md", "report", "text/markdown", reportMd));
        all.addAll(files);
        if (logsBytes != null)
            all.add(entry("logs/edroid-logs.jsonl", "logs",
                    "application/x-ndjson", logsBytes));
        manifest.put("files", all);
        res.manifest = manifest;
        byte[] manifestBytes = (Json.write(manifest) + "\n").getBytes("UTF-8");

        ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(
                new FileOutputStream(outZip), 65536));
        try {
            put(z, "manifest.json", manifestBytes); res.entries++;
            put(z, "report.md", reportMd); res.entries++;
            for (int i = 0; i < mediaFiles.size(); i++) {
                z.putNextEntry(new ZipEntry(mediaPaths.get(i)));
                InputStream in = new BufferedInputStream(
                        new FileInputStream(mediaFiles.get(i)), 65536);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) z.write(buf, 0, n);
                } finally { in.close(); }
                z.closeEntry();
                res.entries++;
            }
            if (logsBytes != null) {
                put(z, "logs/edroid-logs.jsonl", logsBytes);
                res.entries++;
            }
        } finally { z.close(); }
        res.bytes = outZip.length();
        return res;
    }

    private static Map<String, Object> entry(String path, String kind,
                                             String mime, byte[] bytes) {
        Map<String, Object> e = new LinkedHashMap<String, Object>();
        e.put("path", path);
        e.put("kind", kind);
        e.put("mime", mime);
        e.put("size", (long) bytes.length);
        e.put("sha256", BugReport.sha256(bytes));
        return e;
    }

    private static void put(ZipOutputStream z, String path, byte[] bytes)
            throws IOException {
        z.putNextEntry(new ZipEntry(path));
        z.write(bytes);
        z.closeEntry();
    }

    public static String readText(File f) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(f), 65536);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally { in.close(); }
    }

    public static void writeText(File f, String text) throws IOException {
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        Writer w = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(f), "UTF-8"));
        try { w.write(text); } finally { w.close(); }
    }
}
