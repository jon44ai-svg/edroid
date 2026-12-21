package com.jon.edroid.termux;

import com.jon.edroid.model.Names;

/** Generates the bash scripts eDroid runs inside Termux. Pure string
 *  building (JVM-tested, incl. quoting). Every job: full log teed to
 *  ~/storage/downloads/ApkManager/logs/, built APKs collected to
 *  ~/storage/downloads/ApkManager/apks/, phone memory caps, Termux aapt2
 *  override, clear BUILD OK / BUILD FAILED ending. */
public final class BuildScripts {
    private BuildScripts() {}

    /** Single-quote a string for bash. */
    public static String q(String s) {
        return "'" + (s == null ? "" : s).replace("'", "'\\''") + "'";
    }

    private static String header(String job) {
        return "set -o pipefail\n"
            + "JOB=" + q(Names.sanitize(job)) + "\n"
            + "OUT=\"$HOME/storage/downloads/ApkManager\"\n"
            + "mkdir -p \"$OUT/apks\" \"$OUT/logs\" \"$OUT/zips\" \"$HOME/edroid-builds\"\n"
            + "LOG=\"$OUT/logs/$JOB-$(date +%Y%m%d-%H%M%S).log\"\n"
            + "echo \"== eDroid job: $JOB ==\"\n"
            + "echo \"log: $LOG\"\n";
    }

    private static String footer() {
        return "RC=${PIPESTATUS[0]}\n"
            + "echo \"\"\n"
            + "if [ \"$RC\" -eq 0 ]; then echo \"BUILD OK\"; else echo \"BUILD FAILED (exit $RC)\"; fi\n"
            + "echo \"log saved: $LOG\"\n"
            + "exit $RC\n";
    }

    /** The build step, run with cwd = project root. Auto-detects gradlew /
     *  build.sh / system gradle; descends one level if the wrapper is nested. */
    static String buildStep(String gradleTask) {
        String task = (gradleTask == null || gradleTask.trim().isEmpty())
                ? "assembleDebug" : gradleTask.trim();
        return "if [ ! -x ./gradlew ] && [ ! -f ./build.sh ]; then\n"
            + "  SUB=$(find . -maxdepth 2 -name gradlew -o -maxdepth 2 -name build.sh | head -1)\n"
            + "  if [ -n \"$SUB\" ]; then cd \"$(dirname \"$SUB\")\"; echo \"project dir: $PWD\"; fi\n"
            + "fi\n"
            + "export JAVA_HOME=\"${JAVA_HOME:-/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk}\"\n"
            + "[ -d \"$HOME/android-sdk\" ] && export ANDROID_HOME=\"${ANDROID_HOME:-$HOME/android-sdk}\" ANDROID_SDK_ROOT=\"${ANDROID_SDK_ROOT:-$HOME/android-sdk}\"\n"
            + "if [ -n \"$ANDROID_HOME\" ] && [ ! -f local.properties ]; then echo \"sdk.dir=$ANDROID_HOME\" > local.properties; fi\n"
            + "AAPT2_ARG=\"\"\n"
            + "if command -v aapt2 >/dev/null 2>&1; then AAPT2_ARG=\"-Pandroid.aapt2FromMavenOverride=$(command -v aapt2)\"; echo \"using Termux aapt2: $(command -v aapt2)\"; fi\n"
            + "export GRADLE_OPTS=\"-Xmx2g -Dorg.gradle.workers.max=1\"\n"
            + "if [ -x ./gradlew ]; then\n"
            + "  echo \"running gradle task \"" + q(task) + " \"(workers=1, heap caps for phone)\"\n"
            + "  ./gradlew --max-workers=1 -Dorg.gradle.jvmargs=-Xmx2g"
            + " -Dkotlin.daemon.jvm.options=-Xmx1536m $AAPT2_ARG " + q(task) + "\n"
            + "elif [ -f ./build.sh ]; then\n"
            + "  echo \"running: bash build.sh\"\n"
            + "  bash build.sh\n"
            + "elif command -v gradle >/dev/null 2>&1; then\n"
            + "  gradle --max-workers=1 -Dorg.gradle.jvmargs=-Xmx2g $AAPT2_ARG " + q(task) + "\n"
            + "else\n"
            + "  echo \"ERROR: no gradlew, build.sh or gradle found in $PWD\"; ls -la; exit 2\n"
            + "fi\n"
            + "echo \"-- collecting APKs --\"\n"
            + "FOUND=0\n"
            + "for APK in $(find . -name '*.apk' -not -path '*/intermediates/*' 2>/dev/null); do\n"
            + "  cp -v \"$APK\" \"$OUT/apks/$JOB-$(basename \"$APK\")\" && FOUND=1\n"
            + "done\n"
            + "if [ \"$FOUND\" -eq 0 ]; then echo \"WARNING: build finished but no .apk found\"; fi\n"
            + "ls -lh \"$OUT/apks\" | tail -5\n";
    }

    private static String wrap(String job, String body) {
        return header(job)
            + "{\nset -e\n" + body + "} 2>&1 | tee \"$LOG\"\n"
            + footer();
    }

    /** Clone-or-pull a git repo into ~/edroid-builds/<name>, then build. */
    public static String gitBuild(String gitUrl, String gradleTask) {
        String name = Names.jobName(gitUrl);
        String body = "DIR=\"$HOME/edroid-builds/" + name + "\"\n"
            + "if [ -d \"$DIR/.git\" ]; then\n"
            + "  echo \"updating $DIR\"\n"
            + "  git -C \"$DIR\" pull --ff-only || echo \"pull failed, building current checkout\"\n"
            + "else\n"
            + "  echo \"cloning \"" + q(gitUrl) + "\n"
            + "  git clone --depth 1 " + q(gitUrl) + " \"$DIR\"\n"
            + "fi\n"
            + "cd \"$DIR\"\n"
            + buildStep(gradleTask);
        return wrap(name, body);
    }

    /** Unzip Downloads/ApkManager/zips/<zipName> into ~/edroid-builds/<name>, then build. */
    public static String zipBuild(String zipName, String gradleTask) {
        return zipBuild(zipName, Names.jobName(zipName), gradleTask);
    }

    /** zipFileName = actual file in Downloads/ApkManager/zips (may carry a
     *  unique prefix to avoid MediaStore renames); jobName names the build dir. */
    public static String zipBuild(String zipFileName, String jobName, String gradleTask) {
        String zipName = zipFileName;
        String name = Names.sanitize(jobName);
        String body = "ZIP=\"$HOME/storage/downloads/ApkManager/zips/" + Names.sanitize(zipName) + "\"\n"
            + "DIR=\"$HOME/edroid-builds/" + name + "\"\n"
            + "[ -f \"$ZIP\" ] || { echo \"ERROR: zip not found: $ZIP\"; exit 2; }\n"
            + "echo \"unzipping $ZIP -> $DIR\"\n"
            + "rm -rf \"$DIR\" && mkdir -p \"$DIR\"\n"
            + "unzip -q -o \"$ZIP\" -d \"$DIR\"\n"
            + "cd \"$DIR\"\n"
            + buildStep(gradleTask);
        return wrap(name, body);
    }

    /** Arbitrary command, logged the same way. */
    public static String custom(String command) {
        return wrap("custom", "cd \"$HOME\"\n" + command + "\n");
    }

    /** Verifies the Termux side of the bridge and build toolchain. */
    public static String setupCheck() {
        String body = "echo \"whoami: $(whoami)  home: $HOME\"\n"
            + "echo \"allow-external-apps: $(grep -h '^allow-external-apps' ~/.termux/termux.properties ~/.config/termux/termux.properties 2>/dev/null || echo 'NOT SET (add allow-external-apps=true)')\"\n"
            + "echo \"storage downloads: $(ls -d ~/storage/downloads 2>/dev/null || echo 'MISSING (run termux-setup-storage)')\"\n"
            + "for t in git java javac gradle aapt2 unzip python3; do printf '%-8s %s\\n' \"$t\" \"$(command -v $t || echo MISSING)\"; done\n"
            + "java -version 2>&1 | head -1\n"
            + "echo \"android-sdk: $(ls -d ~/android-sdk 2>/dev/null || echo 'not at ~/android-sdk')\"\n"
            + "df -h \"$HOME\" | tail -1\n"
            + "grep MemAvailable /proc/meminfo\n"
            + "echo \"SETUP CHECK DONE\"\n";
        return wrap("setup-check", body);
    }
}
