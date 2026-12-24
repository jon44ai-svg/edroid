package com.jon.edroid.termux;

/** R31: install delegation to Termux.
 *
 *  Play Protect hard-blocked eDroid v1.1.1/v1.1.2 as a "hostile
 *  downloader" ("This app can install potentially harmful apps
 *  without your permission", no Install-anyway): an unknown-signer
 *  app that both downloads APKs and holds REQUEST_INSTALL_PACKAGES
 *  matches the dropper pattern, even though every install was
 *  user-tapped and confirmed in the system installer.
 *
 *  Root-cause fix: eDroid no longer holds the install permission
 *  and contains no install intent. It copies the chosen APK to
 *  Downloads/ApkManager/apks/ (MediaStore, permission-free) and
 *  asks Termux -- an established app Jon already grants -- to open
 *  it with termux-open, so Termux is the install originator and
 *  the system installer still asks Jon to confirm. No silent
 *  install, no pm install (Termux's app uid cannot), Play Protect
 *  scanning stays on for the target APK.
 *
 *  Pure string building, JVM-tested. */
public final class InstallScripts {
    private InstallScripts() {}

    /** Bash run inside Termux to open the just-copied APK.
     *  fileName is the canonical library name (pkg_version_code.apk);
     *  MediaStore may rename a repeat copy to "name (1).apk", so the
     *  script picks the newest file with that exact base prefix. */
    public static String openApk(String fileName) {
        String base = fileName == null ? "" : fileName;
        if (base.toLowerCase().endsWith(".apk"))
            base = base.substring(0, base.length() - 4);
        return "set -u\n"
            + "base=" + BuildScripts.q(base) + "\n"
            + "f=\"\"\n"
            + "for d in \"$HOME/storage/downloads/ApkManager/apks\" "
            + "\"/storage/emulated/0/Download/ApkManager/apks\"; do\n"
            + "  [ -d \"$d\" ] || continue\n"
            + "  f=$(ls -t \"$d\"/\"$base\"*.apk 2>/dev/null | head -n 1)\n"
            + "  [ -n \"$f\" ] && break\n"
            + "done\n"
            + "if [ -z \"$f\" ]; then\n"
            + "  echo \"eDroid: $base.apk not found under Downloads/ApkManager/apks\"\n"
            + "  echo \"Run termux-setup-storage once, or tap the file in Downloads.\"\n"
            + "  exit 2\n"
            + "fi\n"
            + "echo \"eDroid: opening $f via Termux; confirm in the system installer.\"\n"
            + "echo \"If Android asks, allow Termux to install unknown apps (one-time).\"\n"
            + "termux-open --view --content-type application/vnd.android.package-archive \"$f\"\n";
    }
}
