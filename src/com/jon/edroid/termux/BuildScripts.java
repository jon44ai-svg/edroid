package com.jon.edroid.termux;

import com.jon.edroid.model.Names;
import java.util.List;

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

    /** R19 compute profile env passed to build-on-phone.sh. */
    public static String computeEnv(String profile) {
        String p = profile == null ? "balanced" : profile.trim().toLowerCase();
        if (!p.equals("eco") && !p.equals("max")) p = "balanced";
        return "export GRAYJAY_BUILD_PROFILE=" + p + "\n"
            + "export EDROID_COMPUTE=" + p + "\n"
            + "echo \"eDroid compute profile: " + p + "\"\n";
    }

    private static String header(String job) {
        return header(job, "balanced");
    }

    private static String header(String job, String profile) {
        return "set -o pipefail\n"
            + computeEnv(profile)
            + "JOB=" + q(Names.sanitize(job)) + "\n"
            + "OUT=\"$HOME/storage/downloads/ApkManager\"\n"
            + "mkdir -p \"$OUT/apks\" \"$OUT/logs\" \"$OUT/zips\" \"$HOME/edroid-builds\"\n"
            + "LOG=\"$OUT/logs/$JOB-$(date +%Y%m%d-%H%M%S).log\"\n"
            + "STATUS=\"$OUT/logs/$JOB.status\"\n"
            + "edroid_step() {\n"
            + "  printf 'job=%s\\nstep=%s\\nupdated=%s\\nlog=%s\\n' \"$JOB\" \"$1\""
            + " \"$(date +%s)\" \"$(basename \"$LOG\")\" > \"$STATUS.tmp\" 2>/dev/null"
            + " && mv \"$STATUS.tmp\" \"$STATUS\" 2>/dev/null || true\n"
            + "  echo \"EDROID_STEP: $1\"\n"
            + "}\n"
            + "echo \"== eDroid job: $JOB ==\"\n"
            + "echo \"log: $LOG\"\n"
            + "edroid_step \"Starting\"\n";
    }

    /** R24: per-job build lock inside Termux. eDroid single-flight
     *  (R23.1) cannot see builds started by a previous eDroid version
     *  or manually; the lock can. flock auto-releases on process
     *  death; mkdir fallback for systems without flock. Exit 75. */
    static String jobLock() {
        return jobLock(null);
    }

    /** Lock per build TREE (R26: stable dir shared across versions),
     *  not per versioned job name, so two versions can never sync/build
     *  over the same tree concurrently. */
    static String jobLock(String lockBase) {
        String lock = (lockBase == null || lockBase.isEmpty())
                ? "$JOB" : Names.sanitize(lockBase);
        return "mkdir -p \"$HOME/edroid-builds\"\n"
            + "LOCK=\"$HOME/edroid-builds/" + lock + ".lock\"\n"
            + "if command -v flock >/dev/null 2>&1; then\n"
            + "  exec 9>\"$LOCK\"\n"
            + "  if ! flock -n 9; then\n"
            + "    echo \"ERROR: another '$JOB' build is already running in Termux (lock: $LOCK).\"\n"
            + "    echo \"Wait for it to finish; do not extract/build over a running tree.\"\n"
            + "    exit 75\n"
            + "  fi\n"
            + "  echo \"build lock acquired: $LOCK (pid $$)\"\n"
            + "elif ! mkdir \"$LOCK.d\" 2>/dev/null; then\n"
            + "  echo \"ERROR: another '$JOB' build may be running (lock dir: $LOCK.d).\"\n"
            + "  echo \"If no build is running, remove it: rmdir $LOCK.d\"\n"
            + "  exit 75\n"
            + "else\n"
            + "  trap 'rmdir \"$LOCK.d\" 2>/dev/null || true' EXIT\n"
            + "  echo \"build lock acquired: $LOCK.d (pid $$)\"\n"
            + "fi\n";
    }

    /** R24: if the zip ships grayjay-build-manifest.txt, the effective
     *  build-on-phone.sh (after overrides/replacements) must match it.
     *  Catches pairing a newer script with an older zip (job-1:
     *  v0.7 script over v0.6 tree) before Gradle starts. */
    static String manifestCheck() {
        return "if [ -f ./grayjay-build-manifest.txt ] && [ -f ./build-on-phone.sh ]; then\n"
            + "  MANIFEST_VERSION=$(sed -n 's/^package_version=//p' ./grayjay-build-manifest.txt | head -1)\n"
            + "  MANIFEST_SHA=$(sed -n 's/^script_sha256=//p' ./grayjay-build-manifest.txt | head -1)\n"
            + "  ACTUAL_SHA=$(sha256sum ./build-on-phone.sh | cut -d' ' -f1)\n"
            + "  echo \"build manifest: package $MANIFEST_VERSION, script sha256 $MANIFEST_SHA\"\n"
            + "  if [ -n \"$MANIFEST_SHA\" ] && [ \"$MANIFEST_SHA\" != \"$ACTUAL_SHA\" ]"
            + " && [ \"${EDROID_ALLOW_SCRIPT_MISMATCH:-0}\" != \"1\" ]; then\n"
            + "    echo \"ERROR: build-on-phone.sh does not match this zip's manifest.\"\n"
            + "    echo \"  manifest script: $MANIFEST_SHA\"\n"
            + "    echo \"  actual script:   $ACTUAL_SHA\"\n"
            + "    echo \"A replacement/override script from another version is probably applied.\"\n"
            + "    echo \"Remove it in eDroid (Build tab, patches) or import the matching zip.\"\n"
            + "    echo \"Override only if you know why: EDROID_ALLOW_SCRIPT_MISMATCH=1\"\n"
            + "    exit 4\n"
            + "  fi\n"
            + "fi\n";
    }

    private static String footer() {
        return "RC=${PIPESTATUS[0]}\n"
            + "echo \"\"\n"
            + "if [ \"$RC\" -eq 0 ]; then edroid_step \"Finished\"; echo \"BUILD OK\";"
            + " else edroid_step \"Failed (exit $RC)\"; echo \"BUILD FAILED (exit $RC)\"; fi\n"
            + "echo \"log saved: $LOG\"\n"
            + "exit $RC\n";
    }

    /** Collect built APKs into $OUT/apks. Also picks up the Grayjay script's
     *  well-known output in $HOME (it copies there + Downloads itself). */
    private static String collectApks() {
        return "edroid_step \"Collecting APKs\"\n"
            + "echo \"-- collecting APKs --\"\n"
            + "FOUND=0\n"
            + "for APK in $(find . -name '*.apk' -not -path '*/intermediates/*' 2>/dev/null); do\n"
            + "  cp -v \"$APK\" \"$OUT/apks/$JOB-$(basename \"$APK\")\" && FOUND=1\n"
            + "done\n"
            + "if [ -f \"$HOME/grayjay-pitch-unstable-arm64.apk\" ]"
            + " && { [ -d ./grayjay-pitch ] || [ \"$(basename \"$PWD\")\" = grayjay-pitch ]; }; then\n"
            + "  cp -v \"$HOME/grayjay-pitch-unstable-arm64.apk\""
            + " \"$OUT/apks/$JOB-grayjay-pitch-unstable-arm64.apk\" && FOUND=1\n"
            + "  echo \"APK also at: $HOME/grayjay-pitch-unstable-arm64.apk"
            + " and $HOME/storage/downloads/grayjay-pitch-unstable-arm64.apk\"\n"
            + "fi\n"
            + "if [ \"$FOUND\" -eq 0 ]; then echo \"WARNING: build finished but no .apk found\"; fi\n"
            + "ls -lh \"$OUT/apks\" | tail -5\n";
    }

    /** The build step, run with cwd = extraction/project root.
     *  Route 1 (preferred): a build-on-phone.sh at the root, or in the parent
     *  of the project dir, is the supported build entry (it knows about
     *  plugins/LFS/zipalign/memory phases a generic gradle call does not) —
     *  run `bash build-on-phone.sh install` from its own directory.
     *  Route 2: generic gradlew / build.sh / system gradle, descending one
     *  level if nested. The wrapper is always invoked via bash: its
     *  #!/usr/bin/env shebang does not exist in Termux (exit 126). */
    static String buildStep(String gradleTask) {
        String task = (gradleTask == null || gradleTask.trim().isEmpty())
                ? "assembleDebug" : gradleTask.trim();
        String flavorHint = "echo \"HINT: if this project uses product flavors, plain "
                + task + " may not exist — set the flavor task (e.g. assembleUnstableDebug)\""
                + " \"in Build settings, or use a zip containing build-on-phone.sh\"\n";
        return "SCRIPT=\"\"\n"
            + "if [ -f ./build-on-phone.sh ]; then SCRIPT=\"$PWD/build-on-phone.sh\"\n"
            + "elif [ -f ../build-on-phone.sh ]; then SCRIPT=\"$(cd .. && pwd)/build-on-phone.sh\"; fi\n"
            + "if [ -n \"$SCRIPT\" ]; then\n"
            + "  echo \"found build-on-phone.sh: $SCRIPT\"\n"
            + "  echo \"using script route: bash build-on-phone.sh install\""
            + " \"(supported entry; skipping generic gradle task " + task + ")\"\n"
            + "  edroid_step \"Running build-on-phone.sh\"\n"
            + "  (cd \"$(dirname \"$SCRIPT\")\" && bash ./build-on-phone.sh install)\n"
            + collectApks()
            + "else\n"
            + "if [ ! -f ./gradlew ] && [ ! -f ./build.sh ]; then\n"
            + "  SUB=$(find . -maxdepth 2 \\( -name gradlew -o -name build.sh \\) | head -1)\n"
            + "  if [ -n \"$SUB\" ]; then cd \"$(dirname \"$SUB\")\"; echo \"project dir: $PWD\"; fi\n"
            + "fi\n"
            + "export JAVA_HOME=\"${JAVA_HOME:-/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk}\"\n"
            + "[ -d \"$HOME/android-sdk\" ] && export ANDROID_HOME=\"${ANDROID_HOME:-$HOME/android-sdk}\" ANDROID_SDK_ROOT=\"${ANDROID_SDK_ROOT:-$HOME/android-sdk}\"\n"
            + "if [ -n \"$ANDROID_HOME\" ] && [ ! -f local.properties ]; then echo \"sdk.dir=$ANDROID_HOME\" > local.properties; fi\n"
            + "AAPT2_ARG=\"\"\n"
            + "if command -v aapt2 >/dev/null 2>&1; then AAPT2_ARG=\"-Pandroid.aapt2FromMavenOverride=$(command -v aapt2)\"; echo \"using Termux aapt2: $(command -v aapt2)\"; fi\n"
            + "export GRADLE_OPTS=\"-Xmx2g -Dorg.gradle.workers.max=1\"\n"
            + "if [ -f ./gradlew ]; then\n"
            + "  edroid_step \"Running Gradle task " + task + "\"\n"
            + "  echo \"running gradle task " + task + " via bash ./gradlew (workers=1, heap caps for phone)\"\n"
            + "  bash ./gradlew --max-workers=1 --build-cache -Dorg.gradle.jvmargs=-Xmx2g"
            + " -Dkotlin.daemon.jvm.options=-Xmx1536m $AAPT2_ARG " + q(task)
            + " || { RC=$?; echo \"ERROR: gradle task " + task + " failed (exit $RC)\"; "
            + flavorHint.trim() + "; exit $RC; }\n"
            + "elif [ -f ./build.sh ]; then\n"
            + "  edroid_step \"Running build.sh\"\n"
            + "  echo \"running: bash build.sh\"\n"
            + "  bash build.sh\n"
            + "elif command -v gradle >/dev/null 2>&1; then\n"
            + "  edroid_step \"Running Gradle task " + task + "\"\n"
            + "  gradle --max-workers=1 --build-cache -Dorg.gradle.jvmargs=-Xmx2g $AAPT2_ARG " + q(task)
            + " || { RC=$?; echo \"ERROR: gradle task " + task + " failed (exit $RC)\"; "
            + flavorHint.trim() + "; exit $RC; }\n"
            + "else\n"
            + "  echo \"ERROR: no build-on-phone.sh, gradlew, build.sh or gradle found in $PWD\"; ls -la; exit 2\n"
            + "fi\n"
            + collectApks()
            + "fi\n";
    }

    private static String wrap(String job, String body) {
        return wrap(job, body, "balanced");
    }

    private static String wrap(String job, String body, String profile) {
        return header(job, profile)
            + "{\nset -e\n" + body + "} 2>&1 | tee \"$LOG\"\n"
            + footer();
    }

    /** Clone-or-pull a git repo into ~/edroid-builds/<name>, then build. */
    public static String gitBuild(String gitUrl, String gradleTask) {
        return gitBuild(gitUrl, gradleTask, "balanced");
    }

    public static String gitBuild(String gitUrl, String gradleTask, String profile) {
        String name = Names.jobName(gitUrl);
        String body = jobLock()
            + "DIR=\"$HOME/edroid-builds/" + name + "\"\n"
            + "if [ -d \"$DIR/.git\" ]; then\n"
            + "  edroid_step \"Updating repo\"\n"
            + "  echo \"updating $DIR\"\n"
            + "  git -C \"$DIR\" pull --ff-only || echo \"pull failed, building current checkout\"\n"
            + "else\n"
            + "  edroid_step \"Cloning repo\"\n"
            + "  echo \"cloning \"" + q(gitUrl) + "\n"
            + "  git clone --depth 1 " + q(gitUrl) + " \"$DIR\"\n"
            + "fi\n"
            + "cd \"$DIR\"\n"
            + "edroid_step \"Building\"\n"
            + buildStep(gradleTask);
        return wrap(name, body, profile);
    }

    /** R20: apply script overrides / replacements / patches staged in
     *  Downloads/ApkManager/overrides. Each item: {kind, fileName,
     *  targetPath, displayName}. Backups .edroid-bak; patches dry-run
     *  first and abort the build on conflict (never half-apply). */
    public static String applyOverrides(List<String[]> items) {
        if (items == null || items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("OVR=\"$HOME/storage/downloads/ApkManager/overrides\"\n");
        sb.append("edroid_step \"Applying overrides/patches\"\n");
        sb.append("echo \"-- applying eDroid overrides/patches --\"\n");
        for (String[] it : items) {
            String kind = it[0], file = it[1], target = it[2], name = it[3];
            if ("script-override".equals(kind)) {
                sb.append("[ -f \"$OVR/").append(file).append("\" ] || { echo \"ERROR: override missing: ")
                  .append(name).append("\"; exit 3; }\n");
                sb.append("[ -f ").append(q(target)).append(" ] && cp ").append(q(target))
                  .append(" ").append(q(target + ".edroid-bak")).append(" || true\n");
                sb.append("cp \"$OVR/").append(file).append("\" ").append(q(target)).append("\n");
                sb.append("echo \"applied script override: ").append(name)
                  .append(" sha256: $(sha256sum ").append(q(target)).append(" | cut -d' ' -f1)\"\n");
            } else if ("replacement".equals(kind)) {
                sb.append("[ -f \"$OVR/").append(file).append("\" ] || { echo \"ERROR: replacement missing: ")
                  .append(name).append("\"; exit 3; }\n");
                sb.append("mkdir -p \"$(dirname ").append(q(target)).append(")\"\n");
                sb.append("[ -f ").append(q(target)).append(" ] && cp ").append(q(target))
                  .append(" ").append(q(target + ".edroid-bak")).append(" || true\n");
                sb.append("cp \"$OVR/").append(file).append("\" ").append(q(target)).append("\n");
                sb.append("echo \"applied replacement: ").append(name).append(" -> ")
                  .append(target).append(" sha256: $(sha256sum ").append(q(target))
                  .append(" | cut -d' ' -f1)\"\n");
            } else if ("patch".equals(kind)) {
                String strip = target == null || target.isEmpty() ? "1" : target;
                sb.append("[ -f \"$OVR/").append(file).append("\" ] || { echo \"ERROR: patch missing: ")
                  .append(name).append("\"; exit 3; }\n");
                sb.append("echo \"patch dry-run: ").append(name).append(" (-p").append(strip).append(")\"\n");
                sb.append("if patch --dry-run -p").append(strip).append(" < \"$OVR/").append(file)
                  .append("\"; then\n");
                sb.append("  patch -p").append(strip)
                  .append(" --backup --suffix=.edroid-bak < \"$OVR/").append(file).append("\"\n");
                sb.append("  echo \"applied patch: ").append(name).append("\"\n");
                // R26: persistent tree — a patch applied by a previous
                // build is still in the tree. Reverse dry-run success
                // means already applied: skip, do not abort as conflict.
                sb.append("elif patch --dry-run -R -p").append(strip).append(" < \"$OVR/")
                  .append(file).append("\" >/dev/null 2>&1; then\n");
                sb.append("  echo \"patch already applied in persistent tree, skipping: ")
                  .append(name).append("\"\n");
                sb.append("else echo \"PATCH CONFLICT: ").append(name)
                  .append(" does not apply cleanly; build aborted, nothing patched\"; exit 3; fi\n");
            }
        }
        return sb.toString();
    }

    /** Unzip Downloads/ApkManager/zips/<zipName> into ~/edroid-builds/<name>, then build. */
    public static String zipBuild(String zipName, String gradleTask) {
        return zipBuild(zipName, Names.jobName(zipName), gradleTask);
    }

    /** zipFileName = actual file in Downloads/ApkManager/zips (may carry a
     *  unique prefix to avoid MediaStore renames); jobName names the build dir. */
    public static String zipBuild(String zipFileName, String jobName, String gradleTask) {
        return zipBuild(zipFileName, jobName, gradleTask, "balanced");
    }

    public static String zipBuild(String zipFileName, String jobName, String gradleTask,
                                  String profile) {
        return zipBuild(zipFileName, jobName, gradleTask, profile, "");
    }

    /** R26 warm sync: write only files whose content changed (CRC32
     *  from the zip central directory vs the tree file), leave
     *  unchanged files completely untouched (mtime + content, so
     *  Gradle/Kotlin incremental state stays valid), delete files
     *  that were in the previous zip but not this one, and preserve
     *  a real ffmpeg-kit.aar over the zip's LFS pointer. Build
     *  outputs (app/build, .gradle, .git) are not in the zip and are
     *  never touched. Falls back to unzip-over-tree without python3. */
    static String warmSync() {
        return "if command -v python3 >/dev/null 2>&1; then\n"
            + "  edroid_step \"Warm sync (changed files only)\"\n"
            + "  echo \"warm sync: $ZIP -> $DIR (changed files only, build cache preserved)\"\n"
            + "  python3 - \"$ZIP\" \"$DIR\" <<'EDROID_WARM_SYNC'\n"
            + "import zipfile, os, sys, binascii, time\n"
            + "zip_path, dest = sys.argv[1], sys.argv[2]\n"
            + "list_path = os.path.join(dest, '.edroid-zip-files')\n"
            + "prev = []\n"
            + "if os.path.isfile(list_path):\n"
            + "    prev = [l.rstrip('\\n') for l in open(list_path, encoding='utf-8') if l.strip()]\n"
            + "changed, removed, preserved = [], [], []\n"
            + "unchanged = 0\n"
            + "with zipfile.ZipFile(zip_path) as z:\n"
            + "    names = set()\n"
            + "    for info in z.infolist():\n"
            + "        if info.is_dir():\n"
            + "            continue\n"
            + "        name = info.filename\n"
            + "        if name.startswith('/') or '..' in name.split('/'):\n"
            + "            print('warm sync: skipping unsafe path', name)\n"
            + "            continue\n"
            + "        names.add(name)\n"
            + "        target = os.path.join(dest, name)\n"
            + "        if (name.endswith('app/aar/ffmpeg-kit.aar') and info.file_size < 1048576\n"
            + "                and os.path.isfile(target) and os.path.getsize(target) > 1048576):\n"
            + "            preserved.append(name); unchanged += 1; continue\n"
            + "        if (os.path.isfile(target) and not os.path.islink(target)\n"
            + "                and os.path.getsize(target) == info.file_size):\n"
            + "            crc = 0\n"
            + "            with open(target, 'rb') as f:\n"
            + "                for chunk in iter(lambda: f.read(262144), b''):\n"
            + "                    crc = binascii.crc32(chunk, crc)\n"
            + "            if (crc & 0xffffffff) == info.CRC:\n"
            + "                unchanged += 1; continue\n"
            + "        parent = os.path.dirname(target)\n"
            + "        if parent:\n"
            + "            os.makedirs(parent, exist_ok=True)\n"
            + "        tmp = target + '.edroid-tmp'\n"
            + "        with z.open(info) as src, open(tmp, 'wb') as out:\n"
            + "            while True:\n"
            + "                chunk = src.read(262144)\n"
            + "                if not chunk:\n"
            + "                    break\n"
            + "                out.write(chunk)\n"
            + "        os.replace(tmp, target)\n"
            + "        mode = (info.external_attr >> 16) & 0o777\n"
            + "        if mode:\n"
            + "            try:\n"
            + "                os.chmod(target, mode)\n"
            + "            except OSError:\n"
            + "                pass\n"
            + "        try:\n"
            + "            ts = time.mktime(info.date_time + (0, 0, -1))\n"
            + "            os.utime(target, (ts, ts))\n"
            + "        except Exception:\n"
            + "            pass\n"
            + "        changed.append(name)\n"
            + "    for name in prev:\n"
            + "        if name in names:\n"
            + "            continue\n"
            + "        if '/build/' in '/' + name or name.startswith('.git/'):\n"
            + "            continue\n"
            + "        target = os.path.join(dest, name)\n"
            + "        if (name.endswith('app/aar/ffmpeg-kit.aar') and os.path.isfile(target)\n"
            + "                and os.path.getsize(target) > 1048576):\n"
            + "            continue\n"
            + "        if os.path.isfile(target) and not os.path.islink(target):\n"
            + "            os.remove(target); removed.append(name)\n"
            + "    with open(list_path + '.tmp', 'w', encoding='utf-8') as f:\n"
            + "        for n in sorted(names):\n"
            + "            f.write(n + '\\n')\n"
            + "    os.replace(list_path + '.tmp', list_path)\n"
            + "print('warm sync: %d changed, %d unchanged (untouched), %d removed'\n"
            + "      % (len(changed), unchanged, len(removed)))\n"
            + "for n in changed[:50]:\n"
            + "    print('  changed:', n)\n"
            + "if len(changed) > 50:\n"
            + "    print('  ... and %d more changed' % (len(changed) - 50))\n"
            + "for n in removed[:20]:\n"
            + "    print('  removed:', n)\n"
            + "for n in preserved:\n"
            + "    print('  preserved real file over zip pointer:', n)\n"
            + "EDROID_WARM_SYNC\n"
            + "else\n"
            + "  edroid_step \"Extracting zip\"\n"
            + "  echo \"unzipping $ZIP -> $DIR (no python3; over existing tree, cache preserved)\"\n"
            + "  FF=\"$(find \"$DIR\" -path '*app/aar/ffmpeg-kit.aar' -size +1M 2>/dev/null | head -1)\"\n"
            + "  [ -n \"$FF\" ] && cp \"$FF\" \"$DIR/.ffmpeg-kit.aar.bak\" || true\n"
            + "  unzip -q -o \"$ZIP\" -d \"$DIR\"\n"
            + "  if [ -f \"$DIR/.ffmpeg-kit.aar.bak\" ]; then\n"
            + "    FF2=\"$(find \"$DIR\" -path '*app/aar/ffmpeg-kit.aar' 2>/dev/null | head -1)\"\n"
            + "    [ -n \"$FF2\" ] && cp \"$DIR/.ffmpeg-kit.aar.bak\" \"$FF2\""
            + " && echo \"preserved real ffmpeg-kit.aar across unzip\"\n"
            + "  fi\n"
            + "fi\n";
    }

    public static String zipBuild(String zipFileName, String jobName, String gradleTask,
                                  String profile, String applyStep) {
        String zipName = zipFileName;
        // R27: canonicalise here too, so JOB/log/status names and the
        // stable tree are right even if a caller passes a renamed
        // Grayjay spelling ("Grayjay_v0.7.5_zip").
        String name = Names.jobName(jobName);
        // R26: ONE persistent build tree per app across versions.
        // The job/log name stays versioned; the tree dir strips the
        // version suffix so app/build + .gradle incremental state
        // survives a new zip version. First run adopts the newest
        // previous versioned tree (mv, same filesystem) instead of
        // starting cold. R18 hash-skip still applies when the zip
        // itself is unchanged.
        String stable = Names.stableBuildName(name);
        String body = "ZIP=\"$HOME/storage/downloads/ApkManager/zips/" + Names.sanitize(zipName) + "\"\n"
            + "DIR=\"$HOME/edroid-builds/" + stable + "\"\n"
            + "echo \"build tree: $DIR (stable across versions; job $JOB)\"\n"
            + "[ -f \"$ZIP\" ] || { echo \"ERROR: zip not found: $ZIP\"; exit 2; }\n"
            + jobLock(stable)
            + "if [ ! -f \"$DIR/.edroid-zip.sha256\" ] && [ ! -f \"$DIR/build-on-phone.sh\" ]; then\n"
            + "  OLD=$(ls -dt \"$HOME\"/edroid-builds/" + stable + "-v*/ 2>/dev/null | head -1) || true\n"
            + "  if [ -n \"${OLD:-}\" ] && { [ -d \"${OLD}grayjay-pitch/app/build\" ]"
            + " || [ -d \"${OLD}app/build\" ] || [ -f \"${OLD}.edroid-zip.sha256\" ]; }; then\n"
            + "    rmdir \"$DIR\" 2>/dev/null || true\n"
            + "    if [ ! -e \"$DIR\" ]; then\n"
            + "      mv \"${OLD%/}\" \"$DIR\"\n"
            + "      edroid_step \"Adopting previous build tree\"\n"
            + "      echo \"warm migration: adopted previous build tree ${OLD%/} -> $DIR"
            + " (incremental state preserved)\"\n"
            + "    fi\n"
            + "  fi\n"
            + "fi\n"
            + "mkdir -p \"$DIR\"\n"
            + "edroid_step \"Hashing zip\"\n"
            + "ZIP_SHA=$(sha256sum \"$ZIP\" | cut -d' ' -f1)\n"
            + "echo \"zip sha256: $ZIP_SHA\"\n"
            + "STAMP=\"$DIR/.edroid-zip.sha256\"\n"
            + "if [ -f \"$STAMP\" ] && [ \"$(cat \"$STAMP\")\" = \"$ZIP_SHA\" ]"
            + " && [ -f \"$DIR/build-on-phone.sh\" ]; then\n"
            + "  edroid_step \"Cached extraction (skipping unzip)\"\n"
            + "  echo \"zip unchanged: cached extraction, skipping unzip (build cache preserved)\"\n"
            + "else\n"
            + warmSync()
            + "  printf '%s' \"$ZIP_SHA\" > \"$STAMP\"\n"
            + "fi\n"
            + "cd \"$DIR\"\n"
            + (applyStep == null ? "" : applyStep)
            + "[ -f ./build-on-phone.sh ] && echo \"build-on-phone.sh sha256: $(sha256sum ./build-on-phone.sh | cut -d' ' -f1)\" || true\n"
            + manifestCheck()
            + "edroid_step \"Building\"\n"
            + buildStep(gradleTask);
        return wrap(name, body, profile);
    }

    /** Arbitrary command, logged the same way. */
    public static String custom(String command) {
        return wrap("custom", "cd \"$HOME\"\n" + command + "\n");
    }

    /** Verifies the Termux side of the bridge and build toolchain. */
    public static String setupCheck() {
        // allow-external-apps: accept optional spaces around '='. (Old code
        // grepped two files; grep exits nonzero when one is missing even on a
        // match, so it printed the line AND a false "NOT SET".)
        String body = "echo \"whoami: $(whoami)  home: $HOME\"\n"
            + "AEA=$(grep -hE '^[[:space:]]*allow-external-apps[[:space:]]*='"
            + " ~/.termux/termux.properties ~/.config/termux/termux.properties 2>/dev/null | tail -1) || true\n"
            + "if printf '%s' \"$AEA\" | grep -qiE '=[[:space:]]*true[[:space:]]*$'; then\n"
            + "  echo \"allow-external-apps: OK ($AEA)\"\n"
            + "elif [ -n \"$AEA\" ]; then\n"
            + "  echo \"allow-external-apps: '$AEA' (needs =true)\"\n"
            + "else\n"
            + "  echo \"allow-external-apps: NOT SET (add allow-external-apps=true)\"\n"
            + "fi\n"
            + "echo \"storage downloads: $(ls -d ~/storage/downloads 2>/dev/null || echo 'MISSING (run termux-setup-storage)')\"\n"
            + "for t in git java javac aapt2 unzip python3; do printf '%-8s %s\\n' \"$t\" \"$(command -v $t || echo MISSING)\"; done\n"
            + "echo \"gradle: $(command -v gradle || echo 'not installed (info only: wrapper builds use ./gradlew)')\"\n"
            + "java -version 2>&1 | head -1 || true\n"
            + "echo \"android-sdk: $(ls -d ~/android-sdk 2>/dev/null || echo 'not at ~/android-sdk')\"\n"
            + "df -h \"$HOME\" | tail -1\n"
            + "grep MemAvailable /proc/meminfo\n"
            + "echo \"SETUP CHECK DONE\"\n";
        return wrap("setup-check", body);
    }
}
