import com.jon.edroid.json.Json;
import com.jon.edroid.model.*;
import com.jon.edroid.net.*;
import com.jon.edroid.store.LogExport;
import com.jon.edroid.store.LogViewer;
import com.jon.edroid.store.LogStore;
import com.jon.edroid.store.BuildHistory;
import com.jon.edroid.store.PatchStore;
import com.jon.edroid.store.ZipStore;
import com.jon.edroid.termux.BuildScripts;
import com.jon.edroid.termux.InstallScripts;
import java.io.*;
import java.util.*;

/** Plain-main JVM tests for eDroid's pure-Java core. Exit 1 on any failure. */
public class TestMain {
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

    static byte[] zipBytes(String entry, String text) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(out);
        z.putNextEntry(new java.util.zip.ZipEntry(entry));
        z.write(text.getBytes("UTF-8"));
        z.closeEntry();
        z.close();
        return out.toByteArray();
    }

    static void writeFile(File f, byte[] bytes, long modified) throws Exception {
        f.getParentFile().mkdirs();
        OutputStream out = new BufferedOutputStream(new FileOutputStream(f));
        try { out.write(bytes); } finally { out.close(); }
        if (modified > 0) f.setLastModified(modified);
    }


    static String runAdoption(File home) throws Exception {
        String script = "DIR=\"$HOME/edroid-builds/grayjay-pitch-phone\"\n"
                + BuildScripts.treeAdoption("grayjay-pitch-phone");
        ProcessBuilder pb = new ProcessBuilder("bash", "-c", script);
        pb.environment().put("HOME", home.getAbsolutePath());
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream in = proc.getInputStream();
        byte[] buf = new byte[4096]; int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        proc.waitFor();
        return new String(out.toByteArray(), "UTF-8");
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== VersionCmp ==");
        check("v1.2.3 > 1.2.2", VersionCmp.isNewer("v1.2.3", "1.2.2"));
        check("1.0.0 == v1.0.0", VersionCmp.compare("1.0.0", "v1.0.0") == 0);
        check("2.0 > 1.9.9", VersionCmp.isNewer("2.0", "1.9.9"));
        check("1.10 > 1.9 (numeric)", VersionCmp.isNewer("1.10", "1.9"));
        check("1.0 > 1.0-alpha", VersionCmp.isNewer("1.0", "1.0-alpha"));
        check("1.0-rc1 > 1.0-beta2", VersionCmp.isNewer("1.0-rc1", "1.0-beta2"));
        check("test-v0.4.2 parses", VersionCmp.isNewer("test-v0.4.2", "test-v0.4.1"));
        check("android-v0.3.0 > 0.2.1", VersionCmp.isNewer("android-v0.3.0", "0.2.1"));
        check("empty < 1.0", VersionCmp.compare("", "1.0") < 0);

        System.out.println("== Names ==");
        eq("canonical apk", "org.fdroid.fdroid_2.1.0-alpha1_2001001.apk",
                Names.canonicalApk("org.fdroid.fdroid", "2.1.0-alpha1", 2001001));
        eq("canonical sanitises", "com.x_1.0_beta_5.apk",
                Names.canonicalApk("com.x", "1.0 beta", 5));
        eq("jobName git url", "edroid", Names.jobName("https://github.com/jon44ai-svg/edroid.git"));
        eq("jobName zip", "grayjay-pitch-phone", Names.jobName("grayjay-pitch-phone.zip"));
        eq("jobName trailing slash", "llm.asm", Names.jobName("https://github.com/jon44ai-svg/llm.asm/"));
        eq("humanSize MB", "13.1 MB", Names.humanSize(13710000));
        eq("humanDuration 0s", "0s", Names.humanDuration(0));
        eq("humanDuration 45s", "45s", Names.humanDuration(45000));
        eq("humanDuration 12m", "12m 05s", Names.humanDuration(725000));
        eq("humanDuration 1h", "1h 03m 09s", Names.humanDuration(3789000));

        System.out.println("== Live build step (R22) ==");
        eq("status parse step", "Building",
                BuildStep.parseStatus("job=x\nstep=Building\nupdated=123\nlog=x.log\n")
                        .get("step"));
        eq("infer phase 1", "Kotlin compile (phase 1/2)",
                BuildStep.inferFromLogTail("--- Phase 1/2: Kotlin compile ---\n"
                        + "some compiler output\n"));
        eq("infer gradle kotlin task", "Compiling Kotlin (:app:compileUnstableDebugKotlin)",
                BuildStep.inferFromLogTail("> Task :app:compileUnstableDebugKotlin\n"
                        + "warning: something\n"));
        eq("infer latest wins", "Dex + package (phase 2/2)",
                BuildStep.inferFromLogTail("--- Phase 1/2: Kotlin compile ---\n"
                        + "> Task :app:compileUnstableDebugKotlin\n"
                        + "--- Phase 2/2: dex + package ---\n"));
        eq("infer cached extraction", "Cached extraction (skipping unzip)",
                BuildStep.inferFromLogTail(
                        "zip unchanged: cached extraction, skipping unzip\n"));
        eq("infer edroid_step marker", "Collecting APKs",
                BuildStep.inferFromLogTail("EDROID_STEP: Collecting APKs\n"));
        eq("infer none", "", BuildStep.inferFromLogTail("hello\nworld\n"));

        System.out.println("== Duplicate zip names (R21) ==");
        eq("canonical zip strips (5)", "grayjay-pitch-phone.zip",
                Names.canonicalZipName("grayjay-pitch-phone (5).zip"));
        eq("canonical zip strips repeated counters", "grayjay-pitch-phone.zip",
                Names.canonicalZipName("grayjay-pitch-phone (5) (6).zip"));
        eq("canonical zip strips old sanitised __5_", "grayjay-pitch-phone.zip",
                Names.canonicalZipName("grayjay-pitch-phone__5_.zip"));
        eq("canonical zip keeps real version", "grayjay-pitch-phone-v0.7.zip",
                Names.canonicalZipName("grayjay-pitch-phone-v0.7 (1).zip"));
        eq("canonical zip keeps meaningful year", "photos__2026_.zip",
                Names.canonicalZipName("photos (2026).zip"));
        eq("jobName strips (5)", "grayjay-pitch-phone",
                Names.jobName("grayjay-pitch-phone (5).zip"));
        eq("jobName strips __5_", "grayjay-pitch-phone",
                Names.jobName("grayjay-pitch-phone__5_.zip"));

        File zipDir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-zip-test-" + System.currentTimeMillis());
        ZipStore zs = new ZipStore(zipDir);
        ZipStore.ZipEntry first = zs.importZip(
                new ByteArrayInputStream(zipBytes("a.txt", "one")),
                "grayjay-pitch-phone (5).zip");
        eq("import (5) stored canonical", "grayjay-pitch-phone.zip", first.name);
        eq("import keeps original name", "grayjay-pitch-phone (5).zip",
                first.originalName);
        ZipStore.ZipEntry same = zs.importZip(
                new ByteArrayInputStream(zipBytes("a.txt", "one")),
                "grayjay-pitch-phone (6).zip");
        check("identical re-import flagged unchanged", same.unchanged);
        eq("identical re-import does not duplicate", 1, zs.list().size());
        ZipStore.ZipEntry newer = zs.importZip(
                new ByteArrayInputStream(zipBytes("a.txt", "two")),
                "grayjay-pitch-phone (7).zip");
        check("newer duplicate replaces", !newer.unchanged
                && !newer.sha256.equals(first.sha256));
        eq("replacement does not duplicate", 1, zs.list().size());

        File migrateDir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-zip-migrate-" + System.currentTimeMillis());
        writeFile(new File(migrateDir, "grayjay-pitch-phone.zip"),
                zipBytes("a.txt", "old"), 1000000L);
        writeFile(new File(migrateDir, "grayjay-pitch-phone__5_.zip"),
                zipBytes("a.txt", "newest"), 2000000L);
        ZipStore migrated = new ZipStore(migrateDir);
        eq("migration collapses duplicates", 1, migrated.list().size());
        eq("migration keeps canonical name", "grayjay-pitch-phone.zip",
                migrated.list().get(0).name);
        check("migration keeps newest bytes",
                "newest".equals(PatchStore.readZipEntry(
                        migrated.list().get(0).file, "a.txt"))
                && migrated.list().get(0).addedAt == 2000000L);
        check("migration logged", !migrated.migrationNotes.isEmpty());

        File patchMigrateDir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-patch-migrate-" + System.currentTimeMillis());
        PatchStore before = new PatchStore(patchMigrateDir);
        before.saveScriptOverride("grayjay-pitch-phone__5_",
                "build-on-phone.sh", "echo migrated\n");
        PatchStore after = new PatchStore(patchMigrateDir);
        eq("patch job migrates to canonical", "echo migrated\n",
                after.scriptOverride("grayjay-pitch-phone", "build-on-phone.sh"));
        check("patch migration logged", !after.migrationNotes.isEmpty());

        System.out.println("== Json generic ==");
        Object doc = Json.parse("{\"a\":[1,2.5,\"x\\u0041\",true,null],\"b\":{\"c\":\"d\"}}");
        Map<String, Object> m = Json.asMap(doc);
        eq("array size", 5, Json.asList(m.get("a")).size());
        eq("unicode escape", "xA", Json.asList(m.get("a")).get(2));
        eq("nested", "d", Json.asMap(m.get("b")).get("c"));
        eq("roundtrip", "{\"k\":\"v\\\"q\",\"n\":42}",
                Json.write(new LinkedHashMap<String, Object>() {{
                    put("k", "v\"q"); put("n", 42L);
                }}));

        System.out.println("== BuildHistory + compute profile ==");
        File histFile = File.createTempFile("edroid-history", ".json");
        histFile.delete();
        BuildHistory hist = new BuildHistory(histFile);
        hist.start("job-1", "grayjay-pitch-phone", "abc123", "eco");
        BuildHistory.Entry done = hist.finish("job-1", 0,
                "zip sha256: abc\nbuild-on-phone.sh sha256: deadbeef\n"
                + "APK also at: /home/u/grayjay.apk and /dl/grayjay.apk\n"
                + "log saved: /dl/logs/job.log\nBUILD OK");
        check("history success", done != null && "success".equals(done.status));
        eq("history script sha", "deadbeef", done.scriptSha256);
        eq("history log path", "/dl/logs/job.log", done.logPath);
        eq("history profile", "eco", done.computeProfile);
        hist.start("job-2", "other", "", "max");
        BuildHistory reloaded = new BuildHistory(histFile);
        eq("history persisted", 2, reloaded.list().size());
        eq("R23 recent running survives restart", 0, reloaded.markInterrupted());
        eq("R23 stale running marked interrupted", 1,
                reloaded.markInterrupted(System.currentTimeMillis()
                        + BuildHistory.RECONCILE_GRACE_MS + 1000));
        eq("history newest first", "job-2", reloaded.list().get(0).id);
        BuildHistory.Entry live = reloaded.start("job-3", "grayjay-pitch-phone",
                "b22a", "balanced");
        eq("history start step", "Sent to Termux", live.currentStep);
        eq("history running elapsed", 90000L,
                live.elapsedMs(live.startedAt + 90000));
        check("history update step",
                reloaded.updateStep("job-3", "Kotlin compile (phase 1/2)",
                        live.startedAt + 60000));
        eq("history step persisted", "Kotlin compile (phase 1/2)",
                new BuildHistory(histFile).find("job-3").currentStep);
        reloaded.markInterrupted(System.currentTimeMillis()
                + BuildHistory.RECONCILE_GRACE_MS + 120000);
        check("history revive interrupted",
                reloaded.revive("job-3", "Dex + package (phase 2/2)",
                        System.currentTimeMillis()));
        check("history revived running", reloaded.find("job-3").isRunning());
        BuildHistory.Entry liveDone = reloaded.finish("job-3", 0, "BUILD OK");
        eq("history finish step", "Finished", liveDone.currentStep);
        check("compute env eco", BuildScripts.computeEnv("eco")
                .contains("GRAYJAY_BUILD_PROFILE=eco"));
        check("compute env invalid->balanced", BuildScripts.computeEnv("turbo")
                .contains("GRAYJAY_BUILD_PROFILE=balanced"));
        String zipScript = BuildScripts.zipBuild("grayjay-pitch-phone.zip",
                "grayjay-pitch-phone", "assembleDebug", "max");
        check("zip script hash-skip", zipScript.contains("cached extraction, skipping unzip"));
        check("zip script no rm -rf dir", !zipScript.contains("rm -rf \"$DIR\""));
        check("zip script preserves ffmpeg", zipScript.contains("preserved real ffmpeg-kit.aar"));
        check("zip script profile env", zipScript.contains("GRAYJAY_BUILD_PROFILE=max"));
        check("zip script writes status file",
                zipScript.contains("STATUS=\"$OUT/logs/$JOB.status\"")
                && zipScript.contains("edroid_step()"));
        check("zip script step markers",
                zipScript.contains("edroid_step \"Hashing zip\"")
                && zipScript.contains("edroid_step \"Building\"")
                && zipScript.contains("edroid_step \"Finished\""));

        System.out.println("== Build-process safety (R23) ==");
        // R23.1/R23.3 single-flight + reconciliation
        File r23File = File.createTempFile("edroid-r23", ".json");
        r23File.delete();
        BuildHistory r23 = new BuildHistory(r23File);
        check("R23 no active build initially",
                !r23.hasActiveBuild(System.currentTimeMillis()));
        BuildHistory.Entry b1 = r23.start("grayjay-aaa-1", "grayjay-pitch-phone",
                "58ac5221", "balanced");
        eq("R23 running build holds slot", b1.id,
                r23.activeEntry(System.currentTimeMillis()).id);
        // Simulate self-update restart 5 min in: still running, slot held.
        BuildHistory afterRestart = new BuildHistory(r23File);
        eq("R23 restart within grace marks none", 0,
                afterRestart.markInterrupted(b1.startedAt + 5 * 60 * 1000));
        check("R23 reconciling build still active",
                afterRestart.hasActiveBuild(b1.startedAt + 5 * 60 * 1000));
        // Late callback finishes it with original identity/duration base.
        BuildHistory.Entry late = afterRestart.finish("grayjay-aaa-1", 1,
                "BUILD FAILED\nlog saved: /dl/logs/job1.log\n");
        check("R23 late callback records failure",
                late != null && "failure".equals(late.status));
        eq("R23 late callback keeps zip sha", "58ac5221", late.zipSha256);
        eq("R23 late callback keeps startedAt", b1.startedAt, late.startedAt);
        check("R23 slot free after callback",
                !afterRestart.hasActiveBuild(System.currentTimeMillis()));
        // Stale interrupted: slot free, but callback still lands.
        BuildHistory.Entry b2 = afterRestart.start("grayjay-bbb-1",
                "grayjay-pitch-phone", "b22a7424", "balanced");
        afterRestart.markInterrupted(b2.startedAt
                + BuildHistory.RECONCILE_GRACE_MS + 1000);
        eq("R23 stale entry interrupted", "interrupted",
                afterRestart.find(b2.id).status);
        check("R23 stale interrupted frees slot",
                !afterRestart.hasActiveBuild(b2.startedAt
                        + BuildHistory.RECONCILE_GRACE_MS + 1000));
        check("R23 recent interrupted holds slot",
                afterRestart.find(b2.id).isActive(b2.startedAt + 60 * 1000));
        BuildHistory.Entry late2 = afterRestart.finish(b2.id, 0, "BUILD OK");
        check("R23 callback revives interrupted to success",
                late2 != null && "success".equals(late2.status)
                && "b22a7424".equals(late2.zipSha256));
        // Manual mark-interrupted escape hatch frees the slot at once.
        BuildHistory.Entry b3 = afterRestart.start("grayjay-ccc-1",
                "grayjay-pitch-phone", "b22a7424", "balanced");
        check("R23 manual mark interrupted",
                afterRestart.markInterruptedById(b3.id));
        check("R23 manual mark frees slot",
                !afterRestart.hasActiveBuild(System.currentTimeMillis()));
        // Legacy duplicate ids: newest open entry wins the callback.
        afterRestart.start("dup-1", "old", "oldsha", "balanced");
        afterRestart.finish("dup-1", 0, "BUILD OK");
        afterRestart.start("dup-1", "new", "newsha", "balanced");
        BuildHistory.Entry dup = afterRestart.finish("dup-1", 1, "BUILD FAILED");
        eq("R23 duplicate id callback hits newest", "newsha", dup.zipSha256);

        // R23.4 excerpt keeps root cause, not just stack tail
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 400; i++)
            big.append("> Task :app:someTask").append(i).append(" UP-TO-DATE\n");
        big.append("FAILURE: Build failed with an exception.\n\n")
           .append("* What went wrong:\n")
           .append("Execution failed for task ':app:compileUnstableDebugKotlin'.\n")
           .append("> Compilation error. See log for more details\n")
           .append("e: /home/u/grayjay/File.kt:42:13 Unresolved reference: pitchShift\n");
        for (int i = 0; i < 400; i++)
            big.append("        at org.gradle.internal.work.Queue.run(Queue.java:")
               .append(i).append(")\n");
        big.append("BUILD FAILED in 8m 48s\n41 actionable tasks: 41 executed\n")
           .append("log saved: /dl/logs/grayjay-235728.log\n");
        String excerpt = BuildHistory.excerptFor(big.toString());
        check("R23 excerpt capped", excerpt.length() <= BuildHistory.EXCERPT_MAX);
        check("R23 excerpt keeps FAILURE block", excerpt.contains("FAILURE:"));
        check("R23 excerpt keeps What went wrong",
                excerpt.contains("What went wrong"));
        check("R23 excerpt keeps root cause",
                excerpt.contains("Unresolved reference: pitchShift"));
        check("R23 excerpt keeps tail", excerpt.contains("BUILD FAILED in 8m 48s")
                && excerpt.contains("log saved: /dl/logs/grayjay-235728.log"));
        StringBuilder errs = new StringBuilder();
        for (int i = 0; i < 500; i++) errs.append("noise line ").append(i).append("\n");
        errs.append("e: /x/Y.kt:7:1 Type mismatch: inferred String but Int expected\n");
        for (int i = 0; i < 500; i++) errs.append("stack frame ").append(i).append("\n");
        String errExcerpt = BuildHistory.excerptFor(errs.toString());
        check("R23 excerpt keeps e: line without FAILURE block",
                errExcerpt.contains("Type mismatch"));
        eq("R23 short output excerpt unchanged", "BUILD OK",
                BuildHistory.excerptFor("BUILD OK"));

        // R23.5 replacement target canonicalisation
        eq("R23 replacement target strips (4)", "build-on-phone.sh",
                Names.canonicalReplacementTarget("build-on-phone (4).sh"));
        eq("R23 replacement target strips __4_", "build-on-phone.sh",
                Names.canonicalReplacementTarget("build-on-phone__4_.sh"));
        eq("R23 replacement target keeps plain name", "File.kt",
                Names.canonicalReplacementTarget("File.kt"));
        eq("R23 replacement target keeps meaningful year", "notes (2026).txt",
                Names.canonicalReplacementTarget("notes (2026).txt"));
        eq("R23 replacement target no extension", "Makefile",
                Names.canonicalReplacementTarget("Makefile (2)"));

        System.out.println("== Structured log viewer + build lock (R24) ==");
        String jsonl = "{\"schema\":\"edroid.log/1\",\"type\":\"header\","
                + "\"exported_at\":\"2026-12-22T00:21:59.305+02:00\","
                + "\"app\":{\"name\":\"eDroid\",\"version\":\"1.0.5\"},"
                + "\"device\":{\"manufacturer\":\"realme\",\"model\":\"RMX3741\",\"android\":\"15\"}}\n"
                + "{\"type\":\"event\",\"ts\":\"2026-12-21T23:57:27.839+02:00\",\"seq\":11,"
                + "\"session\":\"f0713de9\",\"level\":\"info\",\"cat\":\"build\","
                + "\"msg\":\"build started: grayjay zip sha 58ac5221\"}\n"
                + "{\"type\":\"event\",\"ts\":\"2026-12-22T00:07:11.113+02:00\",\"seq\":13,"
                + "\"session\":\"dc8433dd\",\"level\":\"error\",\"cat\":\"termux\","
                + "\"msg\":\"job grayjay-1 exit=1 BUILD FAILED\","
                + "\"data\":{\"job\":\"grayjay-1\",\"exit_code\":1}}\n"
                + "not json noise\n"
                + "{\"type\":\"footer\",\"events\":2,\"errors\":1}\n";
        LogViewer.Parsed lp = LogViewer.parse(jsonl);
        check("R24 detects edroid log", lp.looksLikeEdroidLog);
        eq("R24 parses events only", 2, lp.events.size());
        eq("R24 counts errors", 1, lp.errors);
        eq("R24 human time", "2026-12-22 00:07:11", lp.events.get(1).humanTime());
        eq("R24 clock time", "00:07:11", lp.events.get(1).clockTime());
        check("R24 header summary", LogViewer.headerSummary(lp.header)
                .contains("eDroid v1.0.5")
                && LogViewer.headerSummary(lp.header).contains("RMX3741"));
        eq("R24 filter errors", 1,
                LogViewer.filter(lp.events, "errors", "").size());
        eq("R24 filter builds newest first", "dc8433dd",
                LogViewer.filter(lp.events, "builds", "").get(0).session);
        eq("R24 search msg", 1,
                LogViewer.filter(lp.events, "all", "58ac5221").size());
        eq("R24 search data", 1,
                LogViewer.filter(lp.events, "all", "exit_code").size());
        check("R24 pretty data", lp.events.get(1).prettyData()
                .contains("exit_code: 1"));
        check("R24 copy text human", lp.events.get(1).copyText()
                .startsWith("2026-12-22 00:07:11 [error] [termux]"));
        check("R24 plain text not edroid log",
                !LogViewer.parse("BUILD FAILED\nplain").looksLikeEdroidLog);
        String r24Script = BuildScripts.zipBuild("grayjay-pitch-phone.zip",
                "grayjay-pitch-phone", "assembleDebug", "balanced", "");
        check("R24 wrapper takes flock lock", r24Script.contains("flock -n 9"));
        check("R24 lock before unzip",
                r24Script.indexOf("flock -n 9") < r24Script.indexOf("unzip -q -o"));
        check("R24 lock exit 75 message", r24Script.contains("exit 75")
                && r24Script.contains("already running in Termux"));
        check("R24 manifest check present",
                r24Script.contains("grayjay-build-manifest.txt")
                && r24Script.contains("does not match this zip"));
        check("R24 ffmpeg preserved still", r24Script.contains("ffmpeg-kit.aar.bak"));

        System.out.println("== Warm incremental builds (R26) ==");
        eq("stable name strips -v0.7.4", "grayjay-pitch-phone",
                Names.stableBuildName("grayjay-pitch-phone-v0.7.4"));
        eq("stable name strips -v2", "app", Names.stableBuildName("app-v2"));
        eq("stable name no version unchanged", "grayjay-pitch-phone",
                Names.stableBuildName("grayjay-pitch-phone"));
        eq("stable name keeps inner v", "my-v2-app",
                Names.stableBuildName("my-v2-app"));
        eq("stable name keeps trailing digits no v", "app2",
                Names.stableBuildName("app2"));
        String r26Script = BuildScripts.zipBuild("grayjay-pitch-phone-v0.7.5.zip",
                "grayjay-pitch-phone-v0.7.5", "assembleDebug", "balanced", "");
        check("R26 stable build tree dir",
                r26Script.contains("DIR=\"$HOME/edroid-builds/grayjay-pitch-phone\""));
        check("R26 lock per stable tree",
                r26Script.contains("LOCK=\"$HOME/edroid-builds/grayjay-pitch-phone.lock\""));
        check("R26 warm sync present",
                r26Script.contains("warm sync:") && r26Script.contains("EDROID_WARM_SYNC")
                && r26Script.contains("unchanged (untouched)"));
        check("R26 migration adopts old tree",
                r26Script.contains("warm migration: adopted previous build tree"));
        check("R26 lock before warm sync",
                r26Script.indexOf("flock -n 9") < r26Script.indexOf("EDROID_WARM_SYNC"));
        check("R26 step infer warm sync", "Warm sync (changed files only)".equals(
                BuildStep.inferFromLogTail("warm sync: 3 changed, 900 unchanged (untouched), 0 removed\n")));
        check("R26 step infer warm build", "Warm incremental build".equals(
                BuildStep.inferFromLogTail("--- Warm build: single Gradle invocation ---\n")));
        String patchApply = BuildScripts.applyOverrides(
                java.util.Collections.singletonList(
                        new String[]{"patch", "fix.patch", "1", "fix.patch"}));
        check("R26 patch already-applied skip",
                patchApply.contains("patch --dry-run -R -p1")
                && patchApply.contains("already applied in persistent tree"));

        System.out.println("== Grayjay rename + stale heartbeat (R27) ==");
        // The 2026-12-22 incident: the v0.7.5 zip arrived renamed and
        // got a fresh job/tree ("Grayjay_v0.7.5_zip"), losing the warm
        // incremental build. Every spelling maps to the canonical one.
        String[] grayjayVariants = {
            "Grayjay v0.7.5 zip.zip",
            "Grayjay_v0.7.5_zip.zip",
            "GRAYJAY PITCH PHONE V0.7.5.ZIP",
            "grayjay-pitch-phone-v0.7.5.zip",
            "Grayjay phone v0.7.5 (1).zip",
            "Grayjay_v0.7.5__2_.zip",
            "Grayjay v0.7.5 zip (3).zip",
            "Grayjay-v0.7.5.zip",
            "Grayjay pitch-phone 0.7.5.zip",
            "GrayjayPitchPhone v0.7.5.zip",
            "/storage/emulated/0/Download/Grayjay v0.7.5 zip.zip",
        };
        for (String variant : grayjayVariants) {
            eq("R27 canonical " + variant, "grayjay-pitch-phone-v0.7.5.zip",
                    Names.canonicalZipName(variant));
            eq("R27 job " + variant, "grayjay-pitch-phone-v0.7.5",
                    Names.jobName(variant));
            eq("R27 stable tree " + variant, "grayjay-pitch-phone",
                    Names.stableBuildName(Names.jobName(variant)));
        }
        eq("R27 canonical two-part version", "grayjay-pitch-phone-v0.7.zip",
                Names.canonicalZipName("Grayjay pitch v0.7.zip"));
        eq("R27 canonical no version pitch/phone", "grayjay-pitch-phone.zip",
                Names.canonicalZipName("Grayjay pitch phone.zip"));
        eq("R27 job patch-dir spelling", "grayjay-pitch-phone-v0.7.5",
                Names.jobName("Grayjay_v0.7.5_zip"));
        eq("R27 stable tree raw variant", "grayjay-pitch-phone",
                Names.stableBuildName("Grayjay_v0.7.5_zip"));
        // Non-Grayjay / non-fork names are untouched.
        eq("R27 non-grayjay untouched", "myapp_v1.2_zip.zip",
                Names.canonicalZipName("myapp v1.2 zip.zip"));
        eq("R27 grayjay-android untouched", "grayjay-android-v1.2.zip",
                Names.canonicalZipName("grayjay-android-v1.2.zip"));
        eq("R27 grayjay-foo untouched", "grayjay-foo-v1.2.zip",
                Names.canonicalZipName("grayjay-foo-v1.2.zip"));
        eq("R27 plain grayjay not claimed", "grayjay.zip",
                Names.canonicalZipName("grayjay.zip"));
        eq("R27 grayjay beta untouched", "grayjay-v1.2-beta.zip",
                Names.canonicalZipName("grayjay-v1.2-beta.zip"));
        eq("R27 notgrayjay untouched", "notgrayjay_v1.2_zip.zip",
                Names.canonicalZipName("notgrayjay v1.2 zip.zip"));
        eq("R27 non-grayjay job untouched", "myapp-v1.2",
                Names.jobName("myapp-v1.2.zip"));
        // Import + migration of a copy already stored under the bad name.
        File r27Dir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-r27-" + System.currentTimeMillis());
        ZipStore r27 = new ZipStore(r27Dir);
        ZipStore.ZipEntry r27Entry = r27.importZip(
                new ByteArrayInputStream(zipBytes("a.txt", "x")),
                "Grayjay v0.7.5 zip.zip");
        eq("R27 import stored canonical", "grayjay-pitch-phone-v0.7.5.zip",
                r27Entry.name);
        File r27MigrateDir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-r27-migrate-" + System.currentTimeMillis());
        writeFile(new File(r27MigrateDir, "grayjay-pitch-phone-v0.7.5.zip"),
                zipBytes("a.txt", "old"), 1000000L);
        writeFile(new File(r27MigrateDir, "Grayjay_v0.7.5_zip.zip"),
                zipBytes("a.txt", "newest"), 2000000L);
        ZipStore r27Migrated = new ZipStore(r27MigrateDir);
        eq("R27 migration collapses renamed copy", 1, r27Migrated.list().size());
        eq("R27 migration canonical name", "grayjay-pitch-phone-v0.7.5.zip",
                r27Migrated.list().get(0).name);
        check("R27 migration keeps newest bytes",
                "newest".equals(PatchStore.readZipEntry(
                        r27Migrated.list().get(0).file, "a.txt")));
        // Generated script: canonical JOB + warm tree even from a variant.
        String r27Script = BuildScripts.zipBuild(
                "edroid-1-Grayjay_v0.7.5_zip.zip", "Grayjay_v0.7.5_zip",
                "assembleDebug", "balanced", "");
        check("R27 script canonical job",
                r27Script.contains("JOB='grayjay-pitch-phone-v0.7.5'"));
        check("R27 script warm tree",
                r27Script.contains("DIR=\"$HOME/edroid-builds/grayjay-pitch-phone\""));
        check("R27 script lock warm tree",
                r27Script.contains("LOCK=\"$HOME/edroid-builds/grayjay-pitch-phone.lock\""));
        // Stale-heartbeat escape hatch (in-process builds).
        File r27HistFile = File.createTempFile("edroid-r27-hist", ".json");
        r27HistFile.delete();
        BuildHistory r27Hist = new BuildHistory(r27HistFile);
        BuildHistory.Entry hb = r27Hist.start("hb-1",
                "grayjay-pitch-phone-v0.7.5", "sha", "balanced");
        check("R27 fresh heartbeat refuses in-process mark",
                !hb.canMarkInterruptedByUser(true, hb.startedAt + 60 * 1000));
        check("R27 just under threshold refuses",
                !hb.canMarkInterruptedByUser(true,
                        hb.startedAt + BuildHistory.STALE_HEARTBEAT_MS - 1));
        check("R27 stale heartbeat offers in-process mark",
                hb.canMarkInterruptedByUser(true,
                        hb.startedAt + BuildHistory.STALE_HEARTBEAT_MS));
        check("R27 previous-process offers even when fresh",
                hb.canMarkInterruptedByUser(false, hb.startedAt + 60 * 1000));
        BuildHistory.Entry noHb = new BuildHistory.Entry();
        noHb.id = "hb-2"; noHb.status = "running";
        noHb.startedAt = 0; noHb.stepUpdatedAt = 0;
        check("R27 no heartbeat ever is stale",
                noHb.isHeartbeatStale(System.currentTimeMillis())
                && noHb.canMarkInterruptedByUser(true,
                        System.currentTimeMillis()));
        BuildHistory.Entry legacy = new BuildHistory.Entry();
        legacy.id = "hb-3"; legacy.status = "running";
        legacy.startedAt = 1000000L; legacy.stepUpdatedAt = 0;
        check("R27 legacy no stepUpdatedAt uses startedAt heartbeat",
                !legacy.canMarkInterruptedByUser(true, legacy.startedAt + 60000)
                && legacy.canMarkInterruptedByUser(true,
                        legacy.startedAt + BuildHistory.STALE_HEARTBEAT_MS));
        BuildHistory.Entry finishedHb = new BuildHistory.Entry();
        finishedHb.id = "hb-4"; finishedHb.status = "success";
        finishedHb.startedAt = 1000000L; finishedHb.stepUpdatedAt = 1000000L;
        check("R27 finished build cannot be marked",
                !finishedHb.canMarkInterruptedByUser(false,
                        finishedHb.startedAt + BuildHistory.STALE_HEARTBEAT_MS));
        // Manifest / MainActivity version agreement + exactly 3 permissions.
        String manifest = new String(java.nio.file.Files.readAllBytes(
                new File("AndroidManifest.xml").toPath()), "UTF-8");
        String mainActivity = new String(java.nio.file.Files.readAllBytes(
                new File("src/com/jon/edroid/ui/MainActivity.java").toPath()),
                "UTF-8");
        java.util.regex.Matcher mv = java.util.regex.Pattern
                .compile("android:versionName=\"([^\"]+)\"").matcher(manifest);
        java.util.regex.Matcher mc = java.util.regex.Pattern
                .compile("android:versionCode=\"(\\d+)\"").matcher(manifest);
        java.util.regex.Matcher av = java.util.regex.Pattern
                .compile("VERSION = \"([^\"]+)\"").matcher(mainActivity);
        java.util.regex.Matcher ac = java.util.regex.Pattern
                .compile("VERSION_CODE = (\\d+)").matcher(mainActivity);
        check("R27 version fields present",
                mv.find() && mc.find() && av.find() && ac.find());
        eq("R27 versionName matches MainActivity VERSION", mv.group(1), av.group(1));
        eq("R27 versionCode matches MainActivity VERSION_CODE",
                mc.group(1), ac.group(1));
        int permCount = manifest.split("<uses-permission").length - 1;
        eq("R31 exactly 2 permissions", 2, permCount);
        // R31: Play Protect hostile-downloader block (v1.1.1/v1.1.2).
        // eDroid must hold no install permission and contain no
        // install intent; Termux opens the APK instead.
        check("R31 no REQUEST_INSTALL_PACKAGES in manifest",
                !manifest.contains("<uses-permission android:name=\"android.permission.REQUEST_INSTALL_PACKAGES\""));
        check("R31 no canRequestPackageInstalls in MainActivity",
                !mainActivity.contains("canRequestPackageInstalls"));
        String installScript = InstallScripts.openApk("com.jon.edroid_1.2.1_16.apk");
        check("R31 install script uses termux-open view",
                installScript.contains("termux-open --view --content-type application/vnd.android.package-archive"));
        check("R31 install script picks newest copy (MediaStore rename)",
                installScript.contains("ls -t") && installScript.contains("\"$base\"*.apk"));
        check("R31 install script base is canonical name sans .apk",
                installScript.contains("base='com.jon.edroid_1.2.1_16'"));
        check("R31 termux-open has no -c short option (Jon's phone: getopt invalid)",
                !installScript.contains("termux-open --view -c"));
        check("R31 install script never pm install",
                !installScript.contains("pm install"));

        // R27 addendum (v1.0.10): build-tree adoption. Simulate Jon's
        // exact layout: stale stable tree (script present, old
        // manifest/build) + successful renamed Grayjay_v0.7.5_zip.
        System.out.println("== Build-tree adoption (R27 addendum) ==");
        String adoptScript = BuildScripts.zipBuild(
                "grayjay-pitch-phone-v0.7.6.zip", "grayjay-pitch-phone-v0.7.6",
                "assembleDebug", "balanced", "");
        check("R27a adoption in script", adoptScript.contains("EDROID_ADOPT")
                && adoptScript.contains("adopted previous build tree"));
        check("R27a adoption after lock, before warm sync",
                adoptScript.indexOf("flock -n 9") < adoptScript.indexOf("EDROID_ADOPT")
                && adoptScript.indexOf("EDROID_ADOPT") < adoptScript.indexOf("EDROID_WARM_SYNC"));
        check("R27a success marker written",
                adoptScript.contains(".edroid-build-ok"));
        File adoptHome = new File(System.getProperty("java.io.tmpdir"),
                "edroid-adopt-" + System.currentTimeMillis());
        File builds = new File(adoptHome, "edroid-builds");
        long oldT = 1700000000000L, newT = 1800000000000L;
        writeFile(new File(builds, "grayjay-pitch-phone/build-on-phone.sh"),
                "echo stale\n".getBytes("UTF-8"), oldT);
        writeFile(new File(builds, "grayjay-pitch-phone/grayjay-build-manifest.txt"),
                "package_version=0.6.0\n".getBytes("UTF-8"), oldT);
        writeFile(new File(builds, "grayjay-pitch-phone/grayjay-pitch/app/build/stale.txt"),
                "stale".getBytes("UTF-8"), oldT);
        writeFile(new File(builds, "Grayjay_v0.7.5_zip/build-on-phone.sh"),
                "echo new\n".getBytes("UTF-8"), newT);
        writeFile(new File(builds, "Grayjay_v0.7.5_zip/grayjay-build-manifest.txt"),
                "package_version=0.7.5\n".getBytes("UTF-8"), newT);
        writeFile(new File(builds, "Grayjay_v0.7.5_zip/.edroid-zip.sha256"),
                "abc".getBytes("UTF-8"), newT);
        writeFile(new File(builds, "Grayjay_v0.7.5_zip/grayjay-pitch/app/build/warm.txt"),
                "warm".getBytes("UTF-8"), newT);
        String adoptOut = runAdoption(adoptHome);
        check("R27a renamed tree adopted", adoptOut.contains(
                "adopted previous build tree")
                && new File(builds, "grayjay-pitch-phone/grayjay-pitch/app/build/warm.txt").isFile()
                && !new File(builds, "Grayjay_v0.7.5_zip").exists());
        boolean staleAside = false;
        for (String n : builds.list())
            if (n.startsWith("grayjay-pitch-phone.stale-")
                    && new File(builds, n + "/grayjay-pitch/app/build/stale.txt").isFile())
                staleAside = true;
        check("R27a stale tree renamed aside, not deleted", staleAside);
        String adoptOut2 = runAdoption(adoptHome);
        check("R27a adoption idempotent", adoptOut2.contains("no previous build tree")
                && new File(builds, "grayjay-pitch-phone/grayjay-pitch/app/build/warm.txt").isFile());
        // Locked candidate is skipped, stable kept.
        writeFile(new File(builds, "Grayjay_v0.7.6_zip/build-on-phone.sh"),
                "echo locked\n".getBytes("UTF-8"), newT + 100000);
        writeFile(new File(builds, "Grayjay_v0.7.6_zip/grayjay-build-manifest.txt"),
                "package_version=0.7.6\n".getBytes("UTF-8"), newT + 100000);
        new File(builds, "Grayjay_v0.7.6_zip.lock.d").mkdirs();
        String adoptOut3 = runAdoption(adoptHome);
        check("R27a locked candidate skipped", adoptOut3.contains("skipped (build lock held)")
                && new File(builds, "Grayjay_v0.7.6_zip").isDirectory()
                && new File(builds, "grayjay-pitch-phone/grayjay-pitch/app/build/warm.txt").isFile());
        System.out.println("== DiffUtil + PatchStore (R20) ==");
        String diff = DiffUtil.unified("a\nb\nc\n", "a\nB\nc\nd\n", "old", "new");
        check("diff headers", diff.contains("--- old") && diff.contains("+++ new"));
        check("diff del/add", diff.contains("-b") && diff.contains("+B") && diff.contains("+d"));
        check("diff identical", DiffUtil.unified("x\n", "x\n", "a", "b")
                .contains("no differences"));
        check("shell check ok", DiffUtil.basicShellCheck("echo 'hi'") == null);
        check("shell check unbalanced", DiffUtil.basicShellCheck("echo 'hi") != null);
        File patchDir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-patch-test-" + System.currentTimeMillis());
        PatchStore ps = new PatchStore(patchDir);
        ps.saveScriptOverride("grayjay", "build-on-phone.sh", "echo v1\n");
        eq("override read", "echo v1\n", ps.scriptOverride("grayjay", "build-on-phone.sh"));
        ps.saveScriptOverride("grayjay", "build-on-phone.sh", "echo v2\n");
        check("override backup kept", new File(ps.jobDir("grayjay"),
                "override-build-on-phone.sh.bak").isFile());
        ps.revertScriptOverride("grayjay", "build-on-phone.sh");
        check("override reverted", ps.scriptOverride("grayjay", "build-on-phone.sh") == null);
        PatchStore.Item up = ps.addUpload("grayjay", "patch", "fix.patch", "1",
                new ByteArrayInputStream("--- a/x\n+++ b/x\n".getBytes("UTF-8")));
        eq("patch listed", 1, ps.list("grayjay").size());
        check("patch sha recorded", up.sha256.length() == 64);
        String apply = BuildScripts.applyOverrides(java.util.Arrays.asList(
                new String[]{"patch", up.fileName, "1", "fix.patch"},
                new String[]{"replacement", "r.kt", "grayjay-pitch/File.kt", "File.kt"}));
        check("apply patch dry-run", apply.contains("patch --dry-run -p1"));
        check("apply patch backup", apply.contains("--backup --suffix=.edroid-bak"));
        check("apply replacement backup", apply.contains("File.kt.edroid-bak"));

        System.out.println("== GitHub releases sample ==");
        String gh = "[{\"tag_name\":\"android-v0.3.0\",\"name\":\"Manimize\","
                + "\"published_at\":\"2026-12-21T10:21:52Z\",\"prerelease\":false,"
                + "\"html_url\":\"https://github.com/jon44ai-svg/Manimize/releases/tag/android-v0.3.0\","
                + "\"assets\":[{\"name\":\"manimize-v0.3.0-debug.apk\",\"size\":1234567,"
                + "\"browser_download_url\":\"https://github.com/jon44ai-svg/Manimize/releases/download/android-v0.3.0/manimize-v0.3.0-debug.apk\"},"
                + "{\"name\":\"manimize-v0.3.0-debug.apk.sha256\",\"size\":90,"
                + "\"browser_download_url\":\"https://example.invalid/x\"}]}]";
        List<Object> rels = Json.asList(Json.parse(gh));
        eq("one release", 1, rels.size());
        Map<String, Object> rel = Json.asMap(rels.get(0));
        eq("tag", "android-v0.3.0", Json.asString(rel.get("tag_name")));
        eq("assets", 2, Json.asList(rel.get("assets")).size());
        Github.Asset asset = new Github.Asset();
        asset.name = "manimize-v0.3.0-debug.apk";
        check("asset isApk", asset.isApk() && !asset.isZip());

        System.out.println("== BuildScripts ==");
        eq("bash quote", "'a'\\''b'", BuildScripts.q("a'b"));
        String git = BuildScripts.gitBuild("https://github.com/jon44ai-svg/edroid.git", "assembleDebug");
        check("git script clones", git.contains("git clone --depth 1 'https://github.com/jon44ai-svg/edroid.git'"));
        check("git script caps workers", git.contains("--max-workers=1"));
        check("git script aapt2 override", git.contains("aapt2FromMavenOverride"));
        check("git script tees log", git.contains("tee \"$LOG\"")
                && git.contains("ApkManager") && git.contains("/logs/"));
        check("git script collects apks", git.contains("ApkManager\"") && git.contains("$OUT/apks/"));
        check("git script BUILD OK/FAILED", git.contains("BUILD OK") && git.contains("BUILD FAILED"));
        check("git script pipefail", git.contains("set -o pipefail"));
        String evil = BuildScripts.gitBuild("https://x/y.git'; rm -rf ~; echo '", "assembleDebug");
        check("git url injection quoted", !evil.contains("'; rm -rf ~; echo '\"")
                && evil.contains("'\\''; rm -rf"));
        String zip = BuildScripts.zipBuild("edroid-123-grayjay-pitch-phone.zip",
                "grayjay-pitch-phone", "assembleUnstableDebug");
        check("zip script unzips staged file",
                zip.contains("ApkManager/zips/edroid-123-grayjay-pitch-phone.zip"));
        check("zip script job dir", zip.contains("edroid-builds/grayjay-pitch-phone"));
        check("zip script task", zip.contains("'assembleUnstableDebug'"));
        check("zip script prefers build-on-phone.sh route",
                zip.contains("build-on-phone.sh")
                && zip.contains("bash ./build-on-phone.sh install")
                && zip.contains("script route"));
        check("zip script collects grayjay apk from HOME",
                zip.contains("grayjay-pitch-unstable-arm64.apk"));
        check("gradlew invoked via bash, never exec'd (no /usr/bin/env shebang)",
                zip.contains("bash ./gradlew") && !zip.contains("\n  ./gradlew"));
        check("gradle failure hints at flavor task",
                zip.contains("product flavors") && zip.contains("assembleUnstableDebug"));
        String setup = BuildScripts.setupCheck();
        check("setup check allow-external-apps", setup.contains("allow-external-apps"));
        check("setup check accepts spaces around =",
                setup.contains("allow-external-apps[[:space:]]*=")
                && setup.contains("=[[:space:]]*true"));
        check("setup check gradle is info-only",
                setup.contains("info only") && !setup.contains("javac gradle"));

        System.out.println("== LogStore rotation ==");
        File logFile = File.createTempFile("edroid-test", ".log");
        logFile.delete();
        LogStore log = new LogStore(logFile);
        log.log("test", "first line");
        check("log written", log.tail(4096).contains("first line"));
        // pad past 1 MB, then next log() must rotate
        Writer w = new BufferedWriter(new FileWriter(logFile, true));
        char[] pad = new char[8192];
        Arrays.fill(pad, 'x');
        for (int i = 0; i < 140; i++) { w.write(pad); w.write('\n'); }
        w.close();
        log.log("test", "after rotation");
        File rotated = new File(logFile.getParentFile(), logFile.getName() + ".1");
        check("rotated file exists", rotated.exists() && rotated.length() > 1024 * 1024);
        check("new log has fresh line", log.tail(4096).contains("after rotation"));
        log.clear();
        check("clear works", log.tail(4096).contains("cleared"));
        logFile.delete(); rotated.delete();

        System.out.println("== Log export (edroid.log/1) ==");
        File evDir = new File(System.getProperty("java.io.tmpdir"),
                "edroid-logtest-" + System.nanoTime());
        evDir.mkdirs();
        LogStore ls = new LogStore(new File(evDir, "edroid.log"));
        ls.log("app", "started");
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("job", "git-1"); data.put("exit_code", 1);
        ls.log("error", "termux", "job git-1 exit=1\nBUILD FAILED", data);
        ls.log("warn", "install", "unknown-sources not granted");
        Map<String, Object> header = new LinkedHashMap<String, Object>();
        Map<String, Object> appInfo = new LinkedHashMap<String, Object>();
        appInfo.put("name", "eDroid"); appInfo.put("version", "1.0.1");
        header.put("app", appInfo);
        File bundle = new File(evDir, LogExport.fileName());
        int[] counts = LogExport.export(ls.eventsFile(), bundle, header);
        eq("export events", 3, counts[0]);
        eq("export errors", 1, counts[1]);
        eq("export warnings", 1, counts[2]);
        List<String> lines = new ArrayList<String>();
        BufferedReader br = new BufferedReader(new FileReader(bundle));
        String ln; while ((ln = br.readLine()) != null) lines.add(ln);
        br.close();
        eq("bundle lines = header+3+footer", 5, lines.size());
        Map<String, Object> h = Json.asMap(Json.parse(lines.get(0)));
        eq("header schema", "edroid.log/1", Json.asString(h.get("schema")));
        eq("header type", "header", Json.asString(h.get("type")));
        check("header exported_at ISO", Json.asString(h.get("exported_at"))
                .matches("\\d{4}-\\d{2}-\\d{2}T.*"));
        Map<String, Object> ev = Json.asMap(Json.parse(lines.get(2)));
        eq("event level", "error", Json.asString(ev.get("level")));
        eq("event cat", "termux", Json.asString(ev.get("cat")));
        check("event ts ISO", Json.asString(ev.get("ts"))
                .matches("\\d{4}-\\d{2}-\\d{2}T.*"));
        check("event seq/session", Json.asLong(ev.get("seq")) == 2
                && !Json.asString(ev.get("session")).isEmpty());
        eq("event data exit_code", 1L,
                Json.asLong(Json.asMap(ev.get("data")).get("exit_code")));
        Map<String, Object> foot = Json.asMap(Json.parse(lines.get(4)));
        eq("footer type", "footer", Json.asString(foot.get("type")));
        eq("footer errors", 1L, Json.asLong(foot.get("errors")));

        System.out.println("== F-Droid index (real) ==");
        String indexPath = args.length > 0 ? args[0] : "/tmp/fd-index.json";
        File index = new File(indexPath);
        if (!index.exists()) {
            System.out.println("  SKIP no index at " + indexPath);
        } else {
            long t0 = System.currentTimeMillis();
            InputStream in = new BufferedInputStream(new FileInputStream(index), 65536);
            List<FdroidApp> apps;
            try { apps = FdroidRepo.parseIndex(in); } finally { in.close(); }
            long ms = System.currentTimeMillis() - t0;
            System.out.println("  parsed " + apps.size() + " packages in " + ms + " ms");
            check("5150 packages", apps.size() == 5150);
            FdroidApp fd = null;
            for (FdroidApp a : apps) if (a.pkg.equals("org.fdroid.fdroid")) fd = a;
            check("org.fdroid.fdroid present", fd != null);
            if (fd != null) {
                eq("fdroid name", "F-Droid", fd.name);
                check("fdroid summary en-US", fd.summary.toLowerCase().contains("app store"));
                eq("fdroid license", "GPL-3.0-or-later", fd.license);
                eq("fdroid sourceCode", "https://gitlab.com/fdroid/fdroidclient", fd.sourceCode);
                FdroidApp.Version latest = fd.latest();
                check("fdroid latest exists", latest != null);
                if (latest != null) {
                    System.out.println("  fdroid latest: " + latest.versionName
                            + " (" + latest.versionCode + ") " + latest.fileName
                            + " sha " + Names.shortSha(latest.sha256));
                    eq("fdroid latest versionCode", 2001001L, latest.versionCode);
                    eq("fdroid latest file", "/org.fdroid.fdroid_2001001.apk", latest.fileName);
                    eq("fdroid latest sha256",
                            "599571f1c5ca13d6fc9aaff36fde36d754b91d09fa4e910f8530ba25033f29aa",
                            latest.sha256);
                    check("fdroid signer captured", latest.signerSha256.length() == 64);
                }
                check("versions sorted desc", fd.versions.size() < 2
                        || fd.versions.get(0).versionCode >= fd.versions.get(1).versionCode);
            }
            List<FdroidApp> hits = FdroidRepo.search(apps, "termux", 100);
            check("search 'termux' finds com.termux",
                    hits.stream().anyMatch(a -> a.pkg.equals("com.termux")));
            check("search limit respected", FdroidRepo.search(apps, "a", 10).size() == 10);
            // catalog cache roundtrip (JSON-lines) for the whole catalog
            File cacheDir = new File(System.getProperty("java.io.tmpdir"), "edroid-test-cache");
            cacheDir.mkdirs();
            File catalogFile = new File(cacheDir, "fdroid-catalog.jsonl");
            Writer cw = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(catalogFile), "UTF-8"), 65536);
            for (FdroidApp a : apps) { cw.write(Json.write(FdroidRepo.appToJson(a))); cw.write("\n"); }
            cw.close();
            System.out.println("  catalog cache: " + catalogFile.length() + " bytes");
            List<FdroidApp> cached = new FdroidRepo("https://f-droid.org/repo", cacheDir)
                    .loadCachedCatalog();
            eq("catalog roundtrip count", apps.size(), cached.size());
            FdroidApp termux = null;
            for (FdroidApp a : cached) if (a.pkg.equals("com.termux")) termux = a;
            check("catalog roundtrip com.termux latest",
                    termux != null && termux.latest() != null
                    && termux.latest().fileName.startsWith("/com.termux_"));
        }

        System.out.println("== Release picking (R30 independent cadences) ==");
        {
            java.util.List<Github.Release> pickRels = new ArrayList<Github.Release>();
            String[][] spec = {
                {"v1.0.10", "edroid.apk"}, {"logger-v1.0.0", "edroid-logger.apk"},
                {"v1.1.0", "edroid.apk"}, {"logger-v1.2.0", "edroid-logger.apk"},
                {"logger-v9.9.9", "other.apk"}, {"v9.9.9", "edroid-logger.apk"}};
            for (String[] sp : spec) {
                Github.Release r = new Github.Release();
                r.tag = sp[0];
                Github.Asset a = new Github.Asset();
                a.name = sp[1];
                r.assets.add(a);
                pickRels.add(r);
            }
            Github.Release pre = new Github.Release();
            pre.tag = "v2.0.0"; pre.prerelease = true;
            Github.Asset pa = new Github.Asset(); pa.name = "edroid.apk";
            pre.assets.add(pa); pickRels.add(pre);
            eq("manager pick ignores logger releases", "v1.1.0",
                    GithubClient.pickRelease(pickRels, "v", "edroid.apk").tag);
            eq("logger pick ignores manager releases", "logger-v1.2.0",
                    GithubClient.pickRelease(pickRels, "logger-v",
                            "edroid-logger.apk").tag);
            check("no match -> null",
                    GithubClient.pickRelease(pickRels, "nope-", "x.apk") == null);
        }

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
