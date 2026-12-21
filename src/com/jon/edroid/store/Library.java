package com.jon.edroid.store;

import android.content.Context;
import android.content.pm.*;
import com.jon.edroid.json.Json;
import com.jon.edroid.model.*;
import com.jon.edroid.net.Http;
import java.io.*;
import java.util.*;

/** The APK library: app-private apks/ directory, canonical file names,
 *  JSON sidecar metadata per APK (source, sha256, signer, dates).
 *  Every version is kept until Jon deletes it. */
public class Library {
    private final Context ctx;
    public final File dir;

    public Library(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        dir = new File(ctx.getFilesDir(), "apks");
        dir.mkdirs();
    }

    /** Imports an APK stream (download, SAF pick, build output). Parses the
     *  archive for package/version/signer, stores under the canonical name.
     *  expectedSha256 may be "" (then computed and recorded). */
    public ApkEntry importApk(InputStream in, String source, String expectedSha256) throws IOException {
        File tmp = new File(dir, "import-" + System.currentTimeMillis() + ".tmp");
        try {
            copy(in, tmp);
            String sha = Http.sha256Hex(tmp);
            if (expectedSha256 != null && !expectedSha256.isEmpty()
                    && !sha.equalsIgnoreCase(expectedSha256))
                throw new IOException("sha256 mismatch\n expected " + expectedSha256 + "\n got      " + sha);
            ApkEntry e = describe(tmp);
            if (e.pkg.isEmpty()) throw new IOException("not a valid APK (no package found)");
            e.sha256 = sha;
            e.source = source;
            e.addedAt = System.currentTimeMillis();
            e.fileName = Names.canonicalApk(e.pkg, e.versionName, e.versionCode);
            e.file = new File(dir, e.fileName);
            if (e.file.exists()) e.file.delete();
            if (!tmp.renameTo(e.file)) throw new IOException("cannot store " + e.fileName);
            e.size = e.file.length();
            writeSidecar(e);
            return e;
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    public ApkEntry importFile(File f, String source, String expectedSha256) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(f), 65536);
        try { return importApk(in, source, expectedSha256); } finally { in.close(); }
    }

    /** Reads package/version/label/signer from an APK file without installing. */
    public ApkEntry describe(File apk) {
        ApkEntry e = new ApkEntry();
        e.file = apk;
        e.fileName = apk.getName();
        e.size = apk.length();
        PackageManager pm = ctx.getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (pi == null) return e;
        e.pkg = pi.packageName == null ? "" : pi.packageName;
        e.versionName = pi.versionName == null ? "" : pi.versionName;
        e.versionCode = pi.getLongVersionCode();
        if (pi.applicationInfo != null) {
            pi.applicationInfo.sourceDir = apk.getAbsolutePath();
            pi.applicationInfo.publicSourceDir = apk.getAbsolutePath();
            try { e.label = String.valueOf(pi.applicationInfo.loadLabel(pm)); }
            catch (Exception ex) { e.label = e.pkg; }
        }
        try {
            if (pi.signingInfo != null) {
                Signature[] sigs = pi.signingInfo.getApkContentsSigners();
                if (sigs != null && sigs.length > 0)
                    e.signerSha256 = Http.hex(Http.sha256().digest(sigs[0].toByteArray()));
            }
        } catch (Exception ignored) {}
        if (e.label.isEmpty()) e.label = e.pkg;
        return e;
    }

    public List<ApkEntry> list() {
        List<ApkEntry> out = new ArrayList<ApkEntry>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.getName().toLowerCase().endsWith(".apk")) continue;
            ApkEntry e = readSidecar(f);
            if (e == null) {           // sidecar missing: describe + heal
                e = describe(f);
                try { e.sha256 = Http.sha256Hex(f); } catch (IOException ignored) {}
                e.source = "Library";
                e.addedAt = f.lastModified();
                try { writeSidecar(e); } catch (IOException ignored) {}
            }
            out.add(e);
        }
        Collections.sort(out, new Comparator<ApkEntry>() {
            public int compare(ApkEntry a, ApkEntry b) {
                int c = a.label.compareToIgnoreCase(b.label);
                if (c != 0) return c;
                return Long.compare(b.versionCode, a.versionCode);
            }
        });
        return out;
    }

    /** package -> entries, newest version first. */
    public Map<String, List<ApkEntry>> grouped() {
        Map<String, List<ApkEntry>> map = new LinkedHashMap<String, List<ApkEntry>>();
        for (ApkEntry e : list()) {
            List<ApkEntry> l = map.get(e.pkg);
            if (l == null) { l = new ArrayList<ApkEntry>(); map.put(e.pkg, l); }
            l.add(e);
        }
        return map;
    }

    public void delete(ApkEntry e) {
        if (e.file != null) e.file.delete();
        sidecar(e.fileName).delete();
    }

    /** Installed versionCode for a package, or -1 if not installed/visible. */
    public long installedVersionCode(String pkg) {
        try {
            return ctx.getPackageManager().getPackageInfo(pkg, 0).getLongVersionCode();
        } catch (Exception e) { return -1; }
    }
    public String installedVersionName(String pkg) {
        try {
            String v = ctx.getPackageManager().getPackageInfo(pkg, 0).versionName;
            return v == null ? "" : v;
        } catch (Exception e) { return ""; }
    }

    private File sidecar(String apkName) { return new File(dir, apkName + ".json"); }

    private void writeSidecar(ApkEntry e) throws IOException {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("pkg", e.pkg); m.put("label", e.label);
        m.put("versionName", e.versionName); m.put("versionCode", e.versionCode);
        m.put("size", e.size); m.put("sha256", e.sha256);
        m.put("signerSha256", e.signerSha256); m.put("source", e.source);
        m.put("addedAt", e.addedAt);
        OutputStream out = new BufferedOutputStream(new FileOutputStream(sidecar(e.fileName)));
        try { out.write(Json.write(m).getBytes("UTF-8")); } finally { out.close(); }
    }

    private ApkEntry readSidecar(File apk) {
        File sc = sidecar(apk.getName());
        if (!sc.exists()) return null;
        try {
            InputStream in = new BufferedInputStream(new FileInputStream(sc));
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) >= 0) buf.write(b, 0, n);
            in.close();
            Map<String, Object> m = Json.asMap(Json.parse(buf.toString("UTF-8")));
            ApkEntry e = new ApkEntry();
            e.file = apk; e.fileName = apk.getName();
            e.pkg = Json.asString(m.get("pkg")); e.label = Json.asString(m.get("label"));
            e.versionName = Json.asString(m.get("versionName"));
            e.versionCode = Json.asLong(m.get("versionCode"));
            e.size = apk.length(); e.sha256 = Json.asString(m.get("sha256"));
            e.signerSha256 = Json.asString(m.get("signerSha256"));
            e.source = Json.asString(m.get("source"));
            e.addedAt = Json.asLong(m.get("addedAt"));
            if (e.label.isEmpty()) e.label = e.pkg;
            return e.pkg.isEmpty() ? null : e;
        } catch (Exception ex) { return null; }
    }

    static void copy(InputStream in, File dest) throws IOException {
        OutputStream out = new BufferedOutputStream(new FileOutputStream(dest), 65536);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        } finally { out.close(); }
    }
}
