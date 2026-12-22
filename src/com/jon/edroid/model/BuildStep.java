package com.jon.edroid.model;

import java.util.LinkedHashMap;
import java.util.Map;

/** R22 live build step: parse the status file eDroid's Termux wrapper
 *  writes (Downloads/ApkManager/logs/<job>.status) and infer a finer
 *  step from the tail of the build log (Gradle tasks, build-on-phone.sh
 *  phase banners). Pure functions, JVM-tested. */
public final class BuildStep {
    private BuildStep() {}

    /** key=value lines: job, step, updated (epoch seconds), log (basename). */
    public static Map<String, String> parseStatus(String text) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) out.put(line.substring(0, eq).trim(),
                    line.substring(eq + 1).trim());
        }
        return out;
    }

    /**
     * Most recent recognisable step in a log tail, or "" if none.
     * Scans from the end so the latest phase/task wins.
     */
    public static String inferFromLogTail(String tail) {
        if (tail == null || tail.isEmpty()) return "";
        String[] lines = tail.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            String step = stepForLine(line);
            if (!step.isEmpty()) return step;
        }
        return "";
    }

    private static String stepForLine(String line) {
        String l = line.toLowerCase();
        if (l.contains("=== build ok ===") || l.equals("build ok"))
            return "Finished";
        if (l.contains("build failed") || l.startsWith("failure:"))
            return "Failed";
        if (l.startsWith("edroid_step:"))
            return line.substring("EDROID_STEP:".length()).trim();
        if (l.contains("phase 2/2")) return "Dex + package (phase 2/2)";
        if (l.contains("phase 1/2")) return "Kotlin compile (phase 1/2)";
        if (l.contains("warm build:")) return "Warm incremental build";
        if (l.contains("warm sync:")) return "Warm sync (changed files only)";
        if (l.contains("warm migration:")) return "Adopting previous build tree";
        if (line.startsWith("> Task ")) {
            String task = line.substring("> Task ".length()).trim();
            int sp = task.indexOf(' ');
            if (sp > 0) task = task.substring(0, sp);
            String t = task.toLowerCase();
            if (t.contains("compile") && t.contains("kotlin"))
                return "Compiling Kotlin (" + task + ")";
            if (t.contains("process") && t.contains("resource"))
                return "Processing resources (" + task + ")";
            if (t.contains("dex") || t.contains("package")
                    || t.contains("bundle") || t.contains("assemble"))
                return "Dex/package (" + task + ")";
            if (t.contains("compile")) return "Compiling (" + task + ")";
            return "Gradle task " + task;
        }
        if (l.contains("building assemble")) return "Building APK (Gradle)";
        if (l.contains("running gradle task")) return "Running Gradle";
        if (l.contains("running build-on-phone.sh")
                || l.contains("script route")) return "Running build-on-phone.sh";
        if (l.contains("collecting apks")) return "Collecting APKs";
        if (l.contains("applying") && (l.contains("override") || l.contains("patch")))
            return "Applying overrides/patches";
        if (l.contains("cached extraction")) return "Cached extraction (skipping unzip)";
        if (l.contains("unzipping")) return "Extracting zip";
        if (l.contains("zip sha256:")) return "Hashing zip";
        if (l.contains("installing termux packages")) return "Installing Termux packages";
        if (l.contains("termux packages: cached")) return "Termux packages (cached)";
        if (l.contains("checking / repairing bundled source plugins")
                || l.startsWith("clone   ")) return "Checking source plugins";
        if (l.contains("source plugins + futopay: cached"))
            return "Source plugins (cached)";
        if (l.contains("fetching ffmpeg-kit")) return "Fetching ffmpeg-kit.aar (36 MB)";
        if (l.contains("aar ok")) return "Checking AARs";
        if (l.contains("installing android sdk")) return "Installing Android SDK";
        if (l.contains("android sdk: cached")) return "Android SDK (cached)";
        if (l.contains("zipalign:")) return "zipalign setup";
        if (l.contains("cloning")) return "Cloning repo";
        if (l.contains("updating /") || l.contains("updating $")) return "Updating repo";
        if (l.contains("grayjay pitch fork phone build")) return "Starting build script";
        return "";
    }
}
