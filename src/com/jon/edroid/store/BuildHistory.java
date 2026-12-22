package com.jon.edroid.store;

import com.jon.edroid.json.Json;
import java.io.*;
import java.util.*;

/** R19 persistent build history: one JSON file in app-private storage.
 *  Records start immediately (so a killed Termux job still leaves a
 *  trace) and completes on the Termux result callback. R23: an entry
 *  still "running" at next launch is only marked interrupted once its
 *  last activity is older than the reconciliation grace window — a
 *  self-update restart minutes into a build must not finalise a build
 *  Termux is still running; its late callback (matched by persisted
 *  job id) still records the real result. Pure Java (JVM-tested). */
public class BuildHistory {
    public static final int MAX_ENTRIES = 100;
    /** R23.4 excerpt cap: root-cause head + tail, not tail only. */
    public static final int EXCERPT_MAX = 8000;
    /** R23.3: activity this recent at restart = build may still be
     *  running in Termux; keep it "running" pending reconciliation. */
    public static final long RECONCILE_GRACE_MS = 20L * 60 * 1000;
    /** R27: no step/log heartbeat for this long = the Termux side is
     *  presumed dead (Termux exited / phone closed mid-build, so no
     *  callback will ever arrive). Only then may a build started by
     *  THIS eDroid process be marked interrupted by hand; while the
     *  heartbeat is fresh the single-flight refusal stands. 10 min is
     *  well past a silent Gradle/Kotlin phase (log mtime/step polls
     *  keep moving) and the dialog still makes Jon confirm in Termux. */
    public static final long STALE_HEARTBEAT_MS = 10L * 60 * 1000;

    public static class Entry {
        public String id = "";
        public long startedAt = 0;
        public long finishedAt = 0;
        public String name = "";          // zip/script/job name
        public String zipSha256 = "";
        public String scriptSha256 = "";
        public String computeProfile = "balanced";
        public String status = "running"; // running|success|failure|interrupted
        public int exitCode = -999;
        public String apkPath = "";
        public long apkSize = 0;
        public String apkSha256 = "";
        public String logPath = "";
        public String excerpt = "";
        /** R22 live/last step ("Kotlin compile (phase 1/2)", …). */
        public String currentStep = "";
        public long stepUpdatedAt = 0;

        public boolean isRunning() { return "running".equals(status); }

        /** Last sign of life: start, or latest polled step update. */
        public long lastActivityAt() {
            // stepUpdatedAt starts at startedAt and only moves forward
            // (manual mark-interrupted backdates it on purpose).
            return stepUpdatedAt > 0 ? stepUpdatedAt : startedAt;
        }

        /**
         * R23.1/R23.3: counts as occupying the single build slot —
         * running, or interrupted so recently that Termux may still
         * be building it (callback/log activity can still revive it).
         */
        public boolean isActive(long now) {
            if (isRunning()) return true;
            return "interrupted".equals(status)
                    && now - lastActivityAt() < RECONCILE_GRACE_MS;
        }

        /** Age of the last step/log heartbeat; MAX_VALUE if none ever
         *  recorded (stepUpdatedAt and startedAt both missing). */
        public long heartbeatAgeMs(long now) {
            long last = lastActivityAt();
            if (last <= 0) return Long.MAX_VALUE;
            return Math.max(0, now - last);
        }

        /** R27: heartbeat stale (or never recorded) past the threshold. */
        public boolean isHeartbeatStale(long now) {
            return heartbeatAgeMs(now) >= STALE_HEARTBEAT_MS;
        }

        /**
         * R23.1 + R27: may Jon mark this active build interrupted to
         * free the single-flight slot? A build from a previous eDroid
         * process: always (he can see the Termux session; eDroid
         * cannot know if it survived the restart). A build started by
         * this process: only once its heartbeat is stale — while it
         * is fresh, Termux is demonstrably still building and a
         * second build would collide in the same tree.
         */
        public boolean canMarkInterruptedByUser(boolean startedByThisProcess,
                                                long now) {
            if (!isActive(now)) return false;
            return !startedByThisProcess || isHeartbeatStale(now);
        }

        /** Elapsed so far for a running build; total once finished. */
        public long elapsedMs(long now) {
            if (finishedAt > startedAt) return finishedAt - startedAt;
            if (isRunning() && startedAt > 0) return Math.max(0, now - startedAt);
            if ("interrupted".equals(status) && lastActivityAt() > startedAt)
                return lastActivityAt() - startedAt;
            return 0;
        }

        public long durationMs() {
            return elapsedMs(System.currentTimeMillis());
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", id); m.put("started_at", startedAt);
            m.put("finished_at", finishedAt); m.put("name", name);
            m.put("zip_sha256", zipSha256); m.put("script_sha256", scriptSha256);
            m.put("compute_profile", computeProfile); m.put("status", status);
            m.put("exit_code", (long) exitCode); m.put("apk_path", apkPath);
            m.put("apk_size", apkSize); m.put("apk_sha256", apkSha256);
            m.put("log_path", logPath); m.put("excerpt", excerpt);
            m.put("current_step", currentStep);
            m.put("step_updated_at", stepUpdatedAt);
            return m;
        }

        static Entry fromMap(Map<String, Object> m) {
            Entry e = new Entry();
            e.id = Json.asString(m.get("id"));
            e.startedAt = Json.asLong(m.get("started_at"));
            e.finishedAt = Json.asLong(m.get("finished_at"));
            e.name = Json.asString(m.get("name"));
            e.zipSha256 = Json.asString(m.get("zip_sha256"));
            e.scriptSha256 = Json.asString(m.get("script_sha256"));
            e.computeProfile = Json.asString(m.get("compute_profile"));
            if (e.computeProfile.isEmpty()) e.computeProfile = "balanced";
            e.status = Json.asString(m.get("status"));
            e.exitCode = (int) Json.asLong(m.get("exit_code"));
            e.apkPath = Json.asString(m.get("apk_path"));
            e.apkSize = Json.asLong(m.get("apk_size"));
            e.apkSha256 = Json.asString(m.get("apk_sha256"));
            e.logPath = Json.asString(m.get("log_path"));
            e.excerpt = Json.asString(m.get("excerpt"));
            e.currentStep = Json.asString(m.get("current_step"));
            e.stepUpdatedAt = Json.asLong(m.get("step_updated_at"));
            return e;
        }
    }

    private final File file;
    private final List<Entry> entries = new ArrayList<Entry>();

    public BuildHistory(File file) {
        this.file = file;
        load();
    }

    private synchronized void load() {
        entries.clear();
        try {
            if (!file.isFile()) return;
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(file), "UTF-8"));
            try {
                char[] buf = new char[8192];
                int n;
                while ((n = r.read(buf)) >= 0) sb.append(buf, 0, n);
            } finally { r.close(); }
            for (Object o : Json.asList(Json.parse(sb.toString())))
                entries.add(Entry.fromMap(Json.asMap(o)));
        } catch (Exception ignored) {
            entries.clear();
        }
    }

    private synchronized void save() {
        try {
            file.getParentFile().mkdirs();
            List<Object> out = new ArrayList<Object>();
            for (Entry e : entries) out.add(e.toMap());
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp));
            try { os.write(Json.write(out).getBytes("UTF-8")); }
            finally { os.close(); }
            if (!tmp.renameTo(file)) {
                OutputStream direct = new BufferedOutputStream(new FileOutputStream(file));
                try { direct.write(Json.write(out).getBytes("UTF-8")); }
                finally { direct.close(); }
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    /** Most recent first. */
    public synchronized List<Entry> list() {
        List<Entry> copy = new ArrayList<Entry>(entries);
        Collections.reverse(copy);
        return copy;
    }

    public synchronized Entry start(String id, String name, String zipSha256,
                                    String computeProfile) {
        Entry e = new Entry();
        e.id = id;
        e.name = name;
        e.zipSha256 = zipSha256 == null ? "" : zipSha256;
        e.computeProfile = computeProfile == null ? "balanced" : computeProfile;
        e.startedAt = System.currentTimeMillis();
        e.status = "running";
        e.currentStep = "Sent to Termux";
        e.stepUpdatedAt = e.startedAt;
        entries.add(e);
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
        save();
        return e;
    }

    /**
     * Record the Termux callback. R23.3: works for running and
     * interrupted entries alike (a callback arriving after a restart /
     * self-update revives the entry to its real result, keeping the
     * original startedAt/zipSha so duration and identity stay right).
     * Legacy job ids were a per-process counter and can repeat across
     * updates, so the newest still-open entry with the id wins.
     */
    public synchronized Entry finish(String id, int exitCode, String stdoutTail) {
        Entry match = null;
        for (Entry e : entries) {
            if (!e.id.equals(id)) continue;
            if (e.isRunning() || "interrupted".equals(e.status)) match = e;
            else if (match == null) match = e;
        }
        if (match == null) return null;
        Entry e = match;
        e.finishedAt = System.currentTimeMillis();
        e.exitCode = exitCode;
        e.status = exitCode == 0 ? "success" : "failure";
        e.currentStep = exitCode == 0 ? "Finished" : "Failed (exit " + exitCode + ")";
        e.stepUpdatedAt = e.finishedAt;
        if (stdoutTail != null) {
            e.excerpt = excerptFor(stdoutTail);
            e.logPath = extractAfter(stdoutTail, "log saved: ");
            e.scriptSha256 = extractAfter(stdoutTail, "build-on-phone.sh sha256: ");
            String apk = extractAfter(stdoutTail, "APK also at: ");
            if (!apk.isEmpty()) e.apkPath = apk.split(" and ")[0].trim();
        }
        save();
        return e;
    }

    /**
     * R23.4: excerpt that keeps the root cause. Gradle prints
     * "FAILURE: Build failed… * What went wrong: <cause>" well before
     * the stack-trace tail; keeping only the last N chars (the old
     * behaviour) threw the cause away — exactly what happened to
     * job-1 in Jon's 2026-12-22 log. Keep the failure block (or the
     * first error lines) plus the tail, capped at EXCERPT_MAX.
     */
    public static String excerptFor(String output) {
        if (output == null) return "";
        if (output.length() <= EXCERPT_MAX) return output;
        int tailLen = 3000;
        String tail = output.substring(output.length() - tailLen);
        String head = failureBlock(output);
        if (head.isEmpty()) head = errorLines(output);
        if (head.isEmpty())
            head = output.substring(0, EXCERPT_MAX - tailLen - 64);
        String joined = head + "\n…[excerpt: root-cause lines + tail; "
                + "full log in Downloads/ApkManager/logs]…\n" + tail;
        return joined.length() <= EXCERPT_MAX ? joined
                : joined.substring(0, EXCERPT_MAX);
    }

    /** The "FAILURE: … * What went wrong: …" block, if present. */
    private static String failureBlock(String output) {
        int i = output.indexOf("FAILURE:");
        if (i < 0) i = output.indexOf("What went wrong");
        if (i < 0) return "";
        int start = Math.max(0, i - 200);
        int end = Math.min(output.length(), i + 3800);
        // Do not duplicate what the tail already shows.
        end = Math.min(end, output.length() - 3000);
        if (end <= start) return "";
        return output.substring(start, end);
    }

    /** First error-looking lines (Kotlin e:, error:, Caused by:, …). */
    private static String errorLines(String output) {
        StringBuilder sb = new StringBuilder();
        String[] lines = output.split("\n");
        int kept = 0;
        for (int i = 0; i < lines.length && kept < 40; i++) {
            String t = lines[i].trim();
            boolean hit = t.startsWith("e: ") || t.startsWith("error:")
                    || t.startsWith("error ") || t.contains("Caused by:")
                    || t.endsWith("FAILED") || t.contains("BUILD FAILED")
                    || t.contains("Exception") && t.contains(": ");
            if (!hit) continue;
            sb.append(lines[i]).append('\n');
            kept++;
            // A couple of context lines after a cause line.
            if (t.contains("Caused by:") || t.startsWith("e: "))
                for (int j = 1; j <= 2 && i + j < lines.length; j++)
                    sb.append(lines[i + j]).append('\n');
            if (sb.length() > 3800) break;
        }
        return sb.toString();
    }

    private static String extractAfter(String text, String marker) {
        int i = text.lastIndexOf(marker);
        if (i < 0) return "";
        String rest = text.substring(i + marker.length());
        int nl = rest.indexOf('\n');
        return (nl >= 0 ? rest.substring(0, nl) : rest).trim();
    }

    /** R22: record the live step for a running entry. Returns true if changed. */
    public synchronized boolean updateStep(String id, String step, long updatedAt) {
        if (step == null || step.trim().isEmpty()) return false;
        for (Entry e : entries) {
            if (!e.id.equals(id)) continue;
            if (!e.isRunning()) return false;
            if (step.equals(e.currentStep) && updatedAt <= e.stepUpdatedAt)
                return false;
            e.currentStep = step;
            e.stepUpdatedAt = Math.max(e.stepUpdatedAt,
                    updatedAt > 0 ? updatedAt : System.currentTimeMillis());
            save();
            return true;
        }
        return false;
    }

    /**
     * An entry marked interrupted because eDroid restarted (e.g. self-update)
     * while Termux kept building: live log activity revives it to running.
     * The eventual Termux callback still finishes it with the real exit code.
     */
    public synchronized boolean revive(String id, String step, long updatedAt) {
        for (Entry e : entries) {
            if (!e.id.equals(id)) continue;
            if (!"interrupted".equals(e.status)) return false;
            e.status = "running";
            e.finishedAt = 0;
            e.exitCode = -999;
            if (step != null && !step.trim().isEmpty()) e.currentStep = step;
            e.stepUpdatedAt = updatedAt > 0 ? updatedAt : System.currentTimeMillis();
            save();
            return true;
        }
        return false;
    }

    public synchronized Entry find(String id) {
        for (Entry e : entries) if (e.id.equals(id)) return e;
        return null;
    }

    public synchronized int markInterrupted() {
        return markInterrupted(System.currentTimeMillis());
    }

    /**
     * R23.3 startup reconciliation. A "running" entry from a previous
     * process is NOT finalised as interrupted while its last activity
     * is inside the grace window: eDroid restarting (self-update)
     * does not stop Termux, and the callback may still arrive. It
     * stays "running" (single-flight slot occupied, live card shown)
     * until the callback finishes it, log polling revives/updates it,
     * or a later launch finds it stale. Returns how many were marked
     * interrupted now. stepUpdatedAt is deliberately not bumped: it
     * records the build's last activity, not eDroid's restart.
     */
    public synchronized int markInterrupted(long now) {
        int marked = 0;
        for (Entry e : entries) {
            if (!"running".equals(e.status)) continue;
            if (now - e.lastActivityAt() < RECONCILE_GRACE_MS) {
                e.currentStep = "Waiting for Termux result (eDroid restarted)";
                continue;
            }
            e.status = "interrupted";
            e.currentStep = "Interrupted (no result reported)";
            marked++;
        }
        save();
        return marked;
    }

    /** R23.1: newest entry occupying the single build slot, or null. */
    public synchronized Entry activeEntry(long now) {
        Entry active = null;
        for (Entry e : entries)
            if (e.isActive(now)) active = e;
        return active;
    }

    public synchronized boolean hasActiveBuild(long now) {
        return activeEntry(now) != null;
    }

    /** Manual escape hatch: user confirmed Termux is not building it. */
    public synchronized boolean markInterruptedById(String id) {
        for (Entry e : entries) {
            if (!e.id.equals(id)) continue;
            if (!e.isRunning() && !"interrupted".equals(e.status)) return false;
            e.status = "interrupted";
            e.currentStep = "Interrupted (marked by user)";
            // Backdate activity so it no longer holds the build slot;
            // a late callback can still finish it with the real result.
            e.stepUpdatedAt = Math.min(e.stepUpdatedAt,
                    System.currentTimeMillis() - RECONCILE_GRACE_MS - 1);
            save();
            return true;
        }
        return false;
    }

    public synchronized void delete(String id) {
        Iterator<Entry> it = entries.iterator();
        while (it.hasNext()) if (it.next().id.equals(id)) it.remove();
        save();
    }

    public synchronized void clear() {
        entries.clear();
        save();
    }
}
