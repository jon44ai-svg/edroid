package com.jon.edroid.store;

import com.jon.edroid.json.Json;
import java.io.*;
import java.util.*;

/** R19 persistent build history: one JSON file in app-private storage.
 *  Records start immediately (so a killed Termux job still leaves a
 *  trace) and completes on the Termux result callback; entries still
 *  "running" at next launch are marked interrupted. Pure Java (JVM-tested). */
public class BuildHistory {
    public static final int MAX_ENTRIES = 100;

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

        /** Elapsed so far for a running build; total once finished. */
        public long elapsedMs(long now) {
            if (finishedAt > startedAt) return finishedAt - startedAt;
            if (isRunning() && startedAt > 0) return Math.max(0, now - startedAt);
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

    public synchronized Entry finish(String id, int exitCode, String stdoutTail) {
        for (Entry e : entries) {
            if (!e.id.equals(id)) continue;
            e.finishedAt = System.currentTimeMillis();
            e.exitCode = exitCode;
            e.status = exitCode == 0 ? "success" : "failure";
            e.currentStep = exitCode == 0 ? "Finished" : "Failed (exit " + exitCode + ")";
            e.stepUpdatedAt = e.finishedAt;
            if (stdoutTail != null) {
                e.excerpt = stdoutTail.length() > 2000
                        ? stdoutTail.substring(stdoutTail.length() - 2000) : stdoutTail;
                e.logPath = extractAfter(stdoutTail, "log saved: ");
                e.scriptSha256 = extractAfter(stdoutTail, "build-on-phone.sh sha256: ");
                String apk = extractAfter(stdoutTail, "APK also at: ");
                if (!apk.isEmpty()) e.apkPath = apk.split(" and ")[0].trim();
            }
            save();
            return e;
        }
        return null;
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
            e.stepUpdatedAt = updatedAt > 0 ? updatedAt : System.currentTimeMillis();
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

    /** Entries still running from a previous process = interrupted. */
    public synchronized int markInterrupted() {
        int marked = 0;
        for (Entry e : entries) {
            if ("running".equals(e.status)) {
                e.status = "interrupted";
                if (e.finishedAt == 0) e.finishedAt = e.startedAt;
                e.currentStep = "Interrupted (no result reported)";
                e.stepUpdatedAt = System.currentTimeMillis();
                marked++;
            }
        }
        if (marked > 0) save();
        return marked;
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
