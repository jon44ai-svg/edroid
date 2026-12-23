package com.jon.edroid.logging;

import com.jon.edroid.json.Json;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Hot-updatable logging-layer configuration (R30).
 *
 *  This is the part that updates in seconds: Quill pushes a new
 *  logging/config.json to the repo, Logger fetches it on launch / tap,
 *  validates + clamps it here, and caches it. No APK reinstall, no
 *  eDroid-manager update. Capture code (the APK) changes rarely;
 *  presets, prompts, capture defaults, bundle contents and redaction
 *  rules change here. Pure Java, JVM-testable. A bad config never
 *  breaks capture: parse() falls back to defaults field by field. */
public final class LoggingConfig {
    public static final String SCHEMA = "edroid.logging-config/1";
    public static final String CONFIG_URL =
            "https://api.github.com/repos/jon44ai-svg/edroid/contents/logging/config.json?ref=main";

    public int version = 1;
    public String updatedAt = "bundled";
    public List<String> appPresets = new ArrayList<String>(Arrays.asList(
            "Grayjay fork", "eDroid", "eDroid Logger", "out-of-pitch", "Other app"));
    public List<String> severities = new ArrayList<String>(Arrays.asList(
            "blocker", "major", "minor", "cosmetic"));
    public Map<String, String> prompts = new LinkedHashMap<String, String>();
    public int screenshotDelayMs = 700;
    public int screenshotQuality = 88;
    public int recordMaxSeconds = 180;
    public int recordFps = 30;
    public int recordBitrate = 6000000;
    public int recordMaxWidth = 1280;
    public boolean includeEdroidLogs = true;
    public boolean includeDevice = true;
    public int maxMediaMb = 200;
    public List<String[]> redaction = new ArrayList<String[]>(); // name, regex, replacement

    public LoggingConfig() {
        prompts.put("title", "One line: what broke?");
        prompts.put("what", "What happened? (optional)");
        prompts.put("expected", "What did you expect?");
        prompts.put("steps", "Steps to reproduce (optional)");
        redaction.add(new String[]{"github-token", "gh[pousr]_[A-Za-z0-9]{20,}",
                "[redacted-github-token]"});
        redaction.add(new String[]{"github-pat", "github_pat_[A-Za-z0-9_]{20,}",
                "[redacted-github-token]"});
        redaction.add(new String[]{"bearer",
                "(?i)Bearer\\s+[A-Za-z0-9._~+/=-]{12,}", "Bearer [redacted]"});
        redaction.add(new String[]{"secret-assignment",
                "(?i)(api[_-]?key|access[_-]?token|password|secret)\\s*[:=]\\s*\\S+",
                "$1=[redacted]"});
    }

    public String prompt(String key) {
        String p = prompts.get(key);
        return p == null || p.isEmpty() ? key : p;
    }

    private static int clamp(long v, int lo, int hi, int dflt) {
        if (v <= 0) return dflt;
        return (int) Math.max(lo, Math.min(hi, v));
    }

    private static List<String> strings(Object o, List<String> dflt) {
        List<Object> raw = Json.asList(o);
        if (raw.isEmpty()) return dflt;
        List<String> out = new ArrayList<String>();
        for (Object v : raw) {
            String s = Json.asString(v).trim();
            if (!s.isEmpty() && s.length() <= 80 && out.size() < 24) out.add(s);
        }
        return out.isEmpty() ? dflt : out;
    }

    /** Parse + validate. Throws only if the document is not a config at
     *  all (wrong schema / not JSON); individual bad fields fall back. */
    public static LoggingConfig parse(String text) throws IOException {
        Map<String, Object> m = Json.asMap(Json.parse(text));
        if (m == null || !SCHEMA.equals(Json.asString(m.get("schema"))))
            throw new IOException("not an " + SCHEMA + " document");
        LoggingConfig c = new LoggingConfig();
        long v = Json.asLong(m.get("version"));
        if (v > 0 && v < 1000000) c.version = (int) v;
        String at = Json.asString(m.get("updated_at"));
        if (!at.isEmpty() && at.length() <= 40) c.updatedAt = at;
        c.appPresets = strings(m.get("app_presets"), c.appPresets);
        c.severities = strings(m.get("severities"), c.severities);
        Map<String, Object> pr = Json.asMap(m.get("prompts"));
        if (pr != null) for (Map.Entry<String, Object> e : pr.entrySet()) {
            String s = Json.asString(e.getValue());
            if (!s.isEmpty() && s.length() <= 160) c.prompts.put(e.getKey(), s);
        }
        Map<String, Object> cap = Json.asMap(m.get("capture"));
        if (cap != null) {
            c.screenshotDelayMs = clamp(Json.asLong(cap.get("screenshot_delay_ms")),
                    0, 10000, c.screenshotDelayMs);
            if (Json.asLong(cap.get("screenshot_delay_ms")) == 0
                    && cap.containsKey("screenshot_delay_ms"))
                c.screenshotDelayMs = 0;
            c.screenshotQuality = clamp(Json.asLong(cap.get("screenshot_quality")),
                    40, 100, c.screenshotQuality);
            c.recordMaxSeconds = clamp(Json.asLong(cap.get("record_max_seconds")),
                    10, 900, c.recordMaxSeconds);
            c.recordFps = clamp(Json.asLong(cap.get("record_fps")), 10, 60, c.recordFps);
            c.recordBitrate = clamp(Json.asLong(cap.get("record_bitrate")),
                    500000, 20000000, c.recordBitrate);
            c.recordMaxWidth = clamp(Json.asLong(cap.get("record_max_width")),
                    480, 2560, c.recordMaxWidth);
        }
        Map<String, Object> b = Json.asMap(m.get("bundle"));
        if (b != null) {
            if (b.get("include_edroid_logs") instanceof Boolean)
                c.includeEdroidLogs = (Boolean) b.get("include_edroid_logs");
            if (b.get("include_device") instanceof Boolean)
                c.includeDevice = (Boolean) b.get("include_device");
            c.maxMediaMb = clamp(Json.asLong(b.get("max_media_mb")), 5, 1024, c.maxMediaMb);
        }
        List<Object> red = Json.asList(m.get("redaction"));
        if (!red.isEmpty()) {
            List<String[]> out = new ArrayList<String[]>();
            for (Object o : red) {
                Map<String, Object> r = Json.asMap(o);
                if (r == null) continue;
                String name = Json.asString(r.get("name"));
                String regex = Json.asString(r.get("regex"));
                String repl = Json.asString(r.get("replacement"));
                if (regex.isEmpty() || regex.length() > 300) continue;
                try { Pattern.compile(regex); } catch (Exception e) { continue; }
                if (repl.isEmpty()) repl = "[redacted]";
                if (repl.length() > 80) repl = "[redacted]";
                out.add(new String[]{name.isEmpty() ? "redact" : name, regex, repl});
                if (out.size() >= 32) break;
            }
            if (!out.isEmpty()) c.redaction = out;
        }
        return c;
    }

    /** Apply redaction rules; returns redacted text. Never throws. */
    public String redact(String text) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        String out = text;
        for (String[] r : redaction) {
            try {
                out = Pattern.compile(r[1]).matcher(out).replaceAll(r[2]);
            } catch (Exception ignored) { /* validated at parse; belt+braces */ }
        }
        return out;
    }
}
