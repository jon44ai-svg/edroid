import com.jon.edroid.json.Json;
import com.jon.edroid.logging.*;
import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** JVM tests for the separated logging layer (R30). Exit 1 on failure. */
public class LoggingTestMain {
    static int passed = 0, failed = 0;
    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  ok  " + name); }
        else { failed++; System.out.println("FAIL  " + name); }
    }
    static void eq(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (!ok) System.out.println("      want=" + want + " got=" + got);
        check(name, ok);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== LoggingConfig ==");
        LoggingConfig d = new LoggingConfig();
        check("defaults sane", d.screenshotDelayMs == 700 && d.recordMaxSeconds == 180
                && d.includeEdroidLogs && !d.appPresets.isEmpty());
        String json = "{\"schema\":\"edroid.logging-config/1\",\"version\":7,"
                + "\"updated_at\":\"2026-12-23T15:00:00+02:00\","
                + "\"app_presets\":[\"Grayjay fork\",\"New App\"],"
                + "\"capture\":{\"screenshot_delay_ms\":0,\"screenshot_quality\":999,"
                + "\"record_max_seconds\":99999,\"record_fps\":24},"
                + "\"bundle\":{\"include_edroid_logs\":false,\"max_media_mb\":50},"
                + "\"redaction\":[{\"name\":\"x\",\"regex\":\"secret-[0-9]+\","
                + "\"replacement\":\"[gone]\"},{\"name\":\"bad\",\"regex\":\"([\","
                + "\"replacement\":\"y\"}]}";
        LoggingConfig c = LoggingConfig.parse(json);
        eq("config version", 7, c.version);
        eq("presets replaced", 2, c.appPresets.size());
        eq("delay 0 honoured", 0, c.screenshotDelayMs);
        eq("quality clamped", 100, c.screenshotQuality);
        eq("record cap clamped", 900, c.recordMaxSeconds);
        eq("fps applied", 24, c.recordFps);
        check("logs toggle applied", !c.includeEdroidLogs);
        eq("bad regex dropped, good kept", 1, c.redaction.size());
        eq("redaction applied", "a [gone] b", c.redact("a secret-123 b"));
        boolean threw = false;
        try { LoggingConfig.parse("{\"schema\":\"nope\"}"); }
        catch (IOException e) { threw = true; }
        check("wrong schema rejected", threw);
        // repo config.json parses (arg = path)
        if (args.length > 0) {
            LoggingConfig repo = LoggingConfig.parse(
                    BundleBuilder.readText(new File(args[0])));
            check("repo config.json parses v" + repo.version, repo.version >= 1
                    && repo.appPresets.contains("Grayjay fork"));
        }
        check("default redaction hides gh token",
                !d.redact("tok ghp_1234567890abcdefghij end").contains("ghp_"));
        check("default redaction hides bearer",
                d.redact("Authorization: Bearer abcdefghijklmnop")
                        .contains("Bearer [redacted]"));

        System.out.println("== BugReport ==");
        BugReport r = new BugReport();
        r.id = "20261223-141200-abc123";
        r.app = "Grayjay fork";
        r.title = "Stem playback dies!! (Sonic flush)";
        r.severity = "blocker";
        r.what = "Tapped play, toast appeared. token ghp_1234567890abcdefghij";
        r.loggerVersion = "1.0.0";
        eq("slug", "stem-playback-dies-sonic-flush", r.slug());
        check("bundle name", r.bundleFileName().startsWith("bug-report-20261223")
                && r.bundleFileName().endsWith(".zip"));
        BugReport.Media m = new BugReport.Media();
        m.fileName = "shot-1.jpg"; m.kind = "screenshot"; m.mime = "image/jpeg";
        m.size = 5; m.width = 1080; m.height = 2400;
        r.media.add(m);
        BugReport r2 = BugReport.fromJson(Json.write(r.toJson()));
        eq("json roundtrip title", r.title, r2.title);
        eq("json roundtrip media", 1, r2.media.size());
        eq("json roundtrip media kind", "screenshot", r2.media.get(0).kind);
        String md = r.markdown(d);
        check("markdown has app/severity/media", md.contains("Grayjay fork")
                && md.contains("blocker") && md.contains("media/shot-1.jpg"));
        check("markdown redacts token", !md.contains("ghp_1234"));

        System.out.println("== BundleBuilder ==");
        File dir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-logging-test-" + System.nanoTime());
        File reportDir = new File(dir, r.id);
        reportDir.mkdirs();
        BundleBuilder.writeText(new File(reportDir, "shot-1.jpg"), "JPEGDATA");
        m.size = 8;
        m.sha256 = BugReport.sha256(new File(reportDir, "shot-1.jpg"));
        File logs = new File(dir, "logs.jsonl");
        BundleBuilder.writeText(logs,
                "{\"schema\":\"edroid.log/1\",\"type\":\"header\"}\n"
                + "{\"type\":\"event\",\"level\":\"info\",\"msg\":\"hi\"}\n"
                + "{\"type\":\"event\",\"level\":\"error\",\"msg\":\"boom ghp_1234567890abcdefghij\"}\n"
                + "{\"type\":\"footer\",\"events\":2,\"errors\":1}\n");
        File out = new File(dir, r.bundleFileName());
        BundleBuilder.Result res = BundleBuilder.build(r, reportDir, logs, d, out);
        check("bundle exists", out.isFile() && res.bytes > 0);
        eq("bundle entries", 4, res.entries);
        check("logs included", res.logsIncluded);
        eq("log events counted", 2, res.logEvents);
        eq("log errors counted", 1, res.logErrors);
        ZipFile z = new ZipFile(out);
        List<String> names = new ArrayList<String>();
        Enumeration<? extends ZipEntry> en = z.entries();
        while (en.hasMoreElements()) names.add(en.nextElement().getName());
        check("zip has manifest/report/media/logs",
                names.contains("manifest.json") && names.contains("report.md")
                && names.contains("media/001-shot-1.jpg")
                && names.contains("logs/edroid-logs.jsonl"));
        String manifestText = readEntry(z, "manifest.json");
        Map<String, Object> man = Json.asMap(Json.parse(manifestText));
        eq("manifest schema", "edroid.bug/1", Json.asString(man.get("schema")));
        eq("manifest app", "Grayjay fork", Json.asString(man.get("app")));
        boolean shaOk = false;
        for (Object o : Json.asList(man.get("files"))) {
            Map<String, Object> f = Json.asMap(o);
            if ("media/001-shot-1.jpg".equals(Json.asString(f.get("path"))))
                shaOk = m.sha256.equals(Json.asString(f.get("sha256")));
        }
        check("manifest media sha256 matches", shaOk);
        check("bundled logs redacted",
                !readEntry(z, "logs/edroid-logs.jsonl").contains("ghp_1234"));
        z.close();
        // no-logs bundle still builds, note explains
        BundleBuilder.Result res2 = BundleBuilder.build(r, reportDir, null, d,
                new File(dir, "nologs.zip"));
        check("no-logs bundle builds", !res2.logsIncluded && res2.entries == 3);
        // media cap enforced
        LoggingConfig tiny = LoggingConfig.parse(
                "{\"schema\":\"edroid.logging-config/1\",\"version\":2,"
                + "\"bundle\":{\"max_media_mb\":5}}");
        m.size = 6L * 1024 * 1024;
        boolean capped = false;
        try {
            BundleBuilder.build(r, reportDir, logs, tiny, new File(dir, "cap.zip"));
        } catch (IOException e) { capped = e.getMessage().contains("cap"); }
        check("media cap enforced with explanation", capped);

        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static String readEntry(ZipFile z, String name) throws IOException {
        InputStream in = z.getInputStream(z.getEntry(name));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }
}
