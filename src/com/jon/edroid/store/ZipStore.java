package com.jon.edroid.store;

import android.content.Context;
import com.jon.edroid.model.Names;
import com.jon.edroid.net.Http;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Zip files kept in app-private storage: the zips Quill sends Jon, GitHub
 *  release .zip assets, source archives to compile in Termux.
 *
 *  R21: repeated downloads arrive as "name (5).zip" (Android/browser
 *  duplicate counter). Imports are stored under the canonical name
 *  ("name.zip"), replacing the previous copy of that logical zip, and
 *  pre-existing duplicate-counter copies already in the store —
 *  including the old sanitised "name__5_.zip" spelling — are migrated:
 *  the newest copy wins and becomes "name.zip", older duplicates are
 *  removed. The build job name therefore stays stable, so the Termux
 *  extraction cache and per-job patches keep matching. */
public class ZipStore {
    public final File dir;
    /** Human-readable notes from duplicate-name migration, for the log. */
    public final List<String> migrationNotes = new ArrayList<String>();

    public static class ZipEntry {
        public File file;
        public String name = "";
        /** Name as picked/downloaded, before canonicalisation. */
        public String originalName = "";
        public long size = 0;
        public String sha256 = "";
        public long addedAt = 0;
        /** True when the imported bytes were identical to the stored copy. */
        public boolean unchanged = false;
    }

    public ZipStore(Context ctx) {
        this(new File(ctx.getFilesDir(), "zips"));
    }

    /** File-based constructor (also used by JVM tests). */
    public ZipStore(File dir) {
        this.dir = dir;
        dir.mkdirs();
        migrateDuplicates();
    }

    public synchronized ZipEntry importZip(InputStream in, String displayName)
            throws IOException {
        String original = displayName == null || displayName.isEmpty()
                ? "archive.zip" : displayName;
        String name = Names.canonicalZipName(original);
        File dest = new File(dir, name);
        File tmp = new File(dir, name + "." + System.nanoTime() + ".tmp");
        boolean unchanged = false;
        try {
            copy(in, tmp);
            // validate it really is a zip before keeping it
            ZipFile zf = new ZipFile(tmp);
            zf.close();
            if (dest.isFile()
                    && Http.sha256Hex(tmp).equals(Http.sha256Hex(dest))) {
                unchanged = true; // same bytes: keep stored copy + its date
            } else {
                if (dest.exists() && !dest.delete())
                    throw new IOException("cannot replace " + name);
                if (!tmp.renameTo(dest)) {
                    copyFile(tmp, dest);
                    tmp.delete();
                }
            }
        } finally { if (tmp.exists()) tmp.delete(); }
        removeDuplicateVariants(name, dest);
        ZipEntry e = describe(dest);
        e.originalName = original;
        e.unchanged = unchanged;
        return e;
    }

    public ZipEntry describe(File f) throws IOException {
        ZipEntry e = new ZipEntry();
        e.file = f; e.name = f.getName(); e.originalName = f.getName();
        e.size = f.length();
        e.addedAt = f.lastModified();
        e.sha256 = Http.sha256Hex(f);
        return e;
    }

    public synchronized List<ZipEntry> list() {
        migrateDuplicates();
        List<ZipEntry> out = new ArrayList<ZipEntry>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.isFile() || !f.getName().toLowerCase().endsWith(".zip")) continue;
            try { out.add(describe(f)); } catch (IOException ignored) {}
        }
        Collections.sort(out, new Comparator<ZipEntry>() {
            public int compare(ZipEntry a, ZipEntry b) { return Long.compare(b.addedAt, a.addedAt); }
        });
        return out;
    }

    /**
     * Collapse "name.zip" / "name (5).zip" / "name__5_.zip" groups to a
     * single canonical file. Newest copy wins; ties prefer the file
     * already carrying the canonical name, then the larger file.
     */
    private void migrateDuplicates() {
        File[] files = dir.listFiles();
        if (files == null) return;
        Map<String, List<File>> groups = new LinkedHashMap<String, List<File>>();
        Map<String, String> canonicalByKey = new HashMap<String, String>();
        for (File f : files) {
            if (!f.isFile() || !f.getName().toLowerCase().endsWith(".zip")) continue;
            String canonical = Names.canonicalZipName(f.getName());
            String key = canonical.toLowerCase(Locale.US);
            List<File> group = groups.get(key);
            if (group == null) {
                group = new ArrayList<File>();
                groups.put(key, group);
                canonicalByKey.put(key, canonical);
            }
            group.add(f);
        }
        for (Map.Entry<String, List<File>> en : groups.entrySet()) {
            String canonical = canonicalByKey.get(en.getKey());
            List<File> group = en.getValue();
            if (group.size() == 1 && group.get(0).getName().equals(canonical))
                continue;
            Collections.sort(group, new Comparator<File>() {
                public int compare(File a, File b) {
                    int c = Long.compare(b.lastModified(), a.lastModified());
                    if (c != 0) return c;
                    boolean aCanon = a.getName().equals(
                            Names.canonicalZipName(a.getName()));
                    boolean bCanon = b.getName().equals(
                            Names.canonicalZipName(b.getName()));
                    if (aCanon != bCanon) return aCanon ? -1 : 1;
                    return Long.compare(b.length(), a.length());
                }
            });
            File keep = group.get(0);
            File dest = new File(dir, canonical);
            boolean moved = true;
            if (!keep.equals(dest)) {
                if (dest.exists() && !dest.equals(keep)) dest.delete();
                if (!keep.renameTo(dest)) {
                    try {
                        copyFile(keep, dest);
                        keep.delete();
                    } catch (IOException e) {
                        moved = false;
                    }
                }
            }
            if (!moved) continue;
            int removed = 0;
            for (int i = 1; i < group.size(); i++) {
                File old = group.get(i);
                if (!old.equals(dest) && old.exists() && old.delete()) removed++;
            }
            StringBuilder note = new StringBuilder("zip name normalised: ")
                    .append(keep.getName()).append(" -> ").append(canonical);
            if (removed > 0)
                note.append("; removed ").append(removed)
                    .append(" older duplicate-counter cop")
                    .append(removed == 1 ? "y" : "ies");
            migrationNotes.add(note.toString());
        }
    }

    /** After an import, drop any stale duplicate-counter variants. */
    private void removeDuplicateVariants(String canonical, File keep) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.isFile() || f.equals(keep)) continue;
            if (!f.getName().toLowerCase().endsWith(".zip")) continue;
            if (Names.canonicalZipName(f.getName()).equalsIgnoreCase(canonical)
                    && f.delete()) {
                migrationNotes.add("removed stale duplicate zip " + f.getName()
                        + " (superseded by " + canonical + ")");
            }
        }
    }

    public List<String> contents(File zip, int limit) throws IOException {
        List<String> out = new ArrayList<String>();
        ZipFile zf = new ZipFile(zip);
        try {
            Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
            int total = 0;
            while (en.hasMoreElements()) {
                java.util.zip.ZipEntry ze = en.nextElement();
                total++;
                if (out.size() < limit)
                    out.add(ze.getName() + (ze.isDirectory() ? "" : "  (" + Names.humanSize(ze.getSize()) + ")"));
            }
            if (total > limit) out.add("… and " + (total - limit) + " more entries (" + total + " total)");
        } finally { zf.close(); }
        return out;
    }

    public synchronized void delete(ZipEntry e) {
        if (e.file != null) e.file.delete();
    }

    private static void copy(InputStream in, File dest) throws IOException {
        OutputStream out = new BufferedOutputStream(new FileOutputStream(dest), 65536);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        } finally { out.close(); }
    }

    private static void copyFile(File src, File dest) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(src), 65536);
        try { copy(in, dest); } finally { in.close(); }
        dest.setLastModified(src.lastModified());
    }
}
