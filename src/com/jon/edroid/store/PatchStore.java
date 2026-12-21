package com.jon.edroid.store;

import com.jon.edroid.json.Json;
import com.jon.edroid.model.Names;
import com.jon.edroid.net.Http;
import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** R20 script overrides + uploaded replacements/patches, per build job.
 *  Stored app-private: filesDir/overrides/<job>/ with a JSON index.
 *  Applied in Termux by generated bash (backups .edroid-bak, patch
 *  dry-run first) — never silently overwrites Jon's edits. */
public class PatchStore {
    public static class Item {
        public String kind = "";       // script-override | replacement | patch
        public String name = "";       // display/file name
        public String targetPath = ""; // path inside build tree (replacement)
        public String fileName = "";   // stored file name
        public String sha256 = "";
        public long addedAt = 0;
        public boolean enabled = true;
    }

    private final File root;
    /** Human-readable notes from duplicate-job migration, for the log. */
    public final List<String> migrationNotes = new ArrayList<String>();

    public PatchStore(File filesDir) {
        root = new File(filesDir, "overrides");
        root.mkdirs();
        migrateDuplicateJobDirs();
    }

    /**
     * R21: jobs created from duplicate-counter zips ("name (5).zip")
     * used to land in "name__5_" while the canonical zip uses "name".
     * Move/merge those override dirs into the canonical job so script
     * edits and patches follow the zip. On a script-override conflict
     * the newer edit stays enabled and the older is kept, disabled.
     */
    private void migrateDuplicateJobDirs() {
        File[] dirs = root.listFiles();
        if (dirs == null) return;
        for (File src : dirs) {
            if (!src.isDirectory()) continue;
            String canonical = Names.jobName(src.getName() + ".zip");
            if (canonical.isEmpty() || canonical.equals(src.getName())) continue;
            File dest = new File(root, canonical);
            if (!dest.exists() && src.renameTo(dest)) {
                migrationNotes.add("patch job normalised: " + src.getName()
                        + " -> " + canonical);
                continue;
            }
            try {
                dest.mkdirs();
                List<Item> merged = list(canonical);
                List<Item> incoming = list(src.getName());
                Map<String, Item> incomingByFile = new HashMap<String, Item>();
                for (Item it : incoming) incomingByFile.put(it.fileName, it);
                File[] files = src.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (!f.isFile() || f.getName().equals("index.json")) continue;
                        String storedName = f.getName();
                        File target = new File(dest, storedName);
                        if (target.exists()) {
                            if (Http.sha256Hex(f).equals(Http.sha256Hex(target))) {
                                f.delete();
                                continue;
                            }
                            storedName = "migrated-" + System.currentTimeMillis()
                                    + "-" + f.getName();
                            target = new File(dest, storedName);
                        }
                        if (!f.renameTo(target)) {
                            copy(f, target);
                            f.delete();
                        }
                        Item it = incomingByFile.get(f.getName());
                        if (it != null) it.fileName = storedName;
                    }
                }
                for (Item it : incoming) {
                    if (!new File(dest, it.fileName).isFile()) continue;
                    boolean duplicate = false;
                    for (Item existing : merged) {
                        if (existing.kind.equals(it.kind)
                                && existing.targetPath.equals(it.targetPath)
                                && existing.sha256.equals(it.sha256)) {
                            duplicate = true;
                            break;
                        }
                    }
                    if (duplicate) continue;
                    if ("script-override".equals(it.kind)) {
                        for (Item existing : merged) {
                            if ("script-override".equals(existing.kind)
                                    && existing.targetPath.equals(it.targetPath)
                                    && existing.enabled && it.enabled) {
                                if (it.addedAt > existing.addedAt) {
                                    existing.enabled = false;
                                    existing.name += " (superseded duplicate)";
                                } else {
                                    it.enabled = false;
                                    it.name += " (superseded duplicate)";
                                }
                            }
                        }
                    }
                    merged.add(it);
                }
                saveIndex(canonical, merged);
                new File(src, "index.json").delete();
                src.delete();
                migrationNotes.add("patch job merged: " + src.getName()
                        + " -> " + canonical);
            } catch (IOException ignored) {
                // Leave the source dir untouched; canonical job still works.
            }
        }
    }

    public File jobDir(String job) {
        File d = new File(root, job.replaceAll("[^A-Za-z0-9._-]", "-"));
        d.mkdirs();
        return d;
    }

    private File indexFile(String job) { return new File(jobDir(job), "index.json"); }

    public synchronized List<Item> list(String job) {
        List<Item> out = new ArrayList<Item>();
        try {
            File f = indexFile(job);
            if (!f.isFile()) return out;
            String text = readText(f);
            for (Object o : Json.asList(Json.parse(text))) {
                Map<String, Object> m = Json.asMap(o);
                Item it = new Item();
                it.kind = Json.asString(m.get("kind"));
                it.name = Json.asString(m.get("name"));
                it.targetPath = Json.asString(m.get("target_path"));
                it.fileName = Json.asString(m.get("file_name"));
                it.sha256 = Json.asString(m.get("sha256"));
                it.addedAt = Json.asLong(m.get("added_at"));
                Object en = m.get("enabled");
                it.enabled = !(en instanceof Boolean) || (Boolean) en;
                out.add(it);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private synchronized void saveIndex(String job, List<Item> items) throws IOException {
        List<Object> out = new ArrayList<Object>();
        for (Item it : items) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("kind", it.kind); m.put("name", it.name);
            m.put("target_path", it.targetPath); m.put("file_name", it.fileName);
            m.put("sha256", it.sha256); m.put("added_at", it.addedAt);
            m.put("enabled", it.enabled);
            out.add(m);
        }
        writeText(indexFile(job), Json.write(out));
    }

    /** Save/replace the edited build script; keeps previous as .bak. */
    public synchronized Item saveScriptOverride(String job, String scriptName,
                                                String content) throws IOException {
        File dir = jobDir(job);
        File target = new File(dir, "override-" + scriptName);
        if (target.isFile()) copy(target, new File(dir, "override-" + scriptName + ".bak"));
        writeText(target, content);
        List<Item> items = list(job);
        items.removeIf(it -> "script-override".equals(it.kind)
                && it.targetPath.equals(scriptName));
        Item it = new Item();
        it.kind = "script-override";
        it.name = scriptName + " (edited)";
        it.targetPath = scriptName;
        it.fileName = target.getName();
        it.sha256 = Http.sha256Hex(target);
        it.addedAt = System.currentTimeMillis();
        items.add(it);
        saveIndex(job, items);
        return it;
    }

    public synchronized String scriptOverride(String job, String scriptName) {
        for (Item it : list(job)) {
            if ("script-override".equals(it.kind) && it.targetPath.equals(scriptName)
                    && it.enabled) {
                try { return readText(new File(jobDir(job), it.fileName)); }
                catch (Exception e) { return null; }
            }
        }
        return null;
    }

    public synchronized void revertScriptOverride(String job, String scriptName)
            throws IOException {
        List<Item> items = list(job);
        Iterator<Item> iter = items.iterator();
        while (iter.hasNext()) {
            Item it = iter.next();
            if ("script-override".equals(it.kind) && it.targetPath.equals(scriptName)) {
                new File(jobDir(job), it.fileName).delete();
                iter.remove();
            }
        }
        saveIndex(job, items);
    }

    public synchronized Item addUpload(String job, String kind, String displayName,
                                       String targetPath, InputStream in)
            throws IOException {
        String safe = displayName.replaceAll("[^A-Za-z0-9._-]", "-");
        File target = new File(jobDir(job),
                kind + "-" + System.currentTimeMillis() + "-" + safe);
        OutputStream out = new BufferedOutputStream(new FileOutputStream(target));
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        } finally { out.close(); }
        Item it = new Item();
        it.kind = kind;
        it.name = displayName;
        it.targetPath = targetPath == null ? "" : targetPath;
        it.fileName = target.getName();
        it.sha256 = Http.sha256Hex(target);
        it.addedAt = System.currentTimeMillis();
        List<Item> items = list(job);
        items.add(it);
        saveIndex(job, items);
        return it;
    }

    public synchronized void remove(String job, Item item) throws IOException {
        List<Item> items = list(job);
        items.removeIf(it -> it.fileName.equals(item.fileName));
        new File(jobDir(job), item.fileName).delete();
        saveIndex(job, items);
    }

    public File fileFor(String job, Item item) {
        return new File(jobDir(job), item.fileName);
    }

    /** Read a text entry (e.g. build-on-phone.sh) from an imported zip. */
    public static String readZipEntry(File zip, String entryName) {
        ZipFile zf = null;
        try {
            zf = new ZipFile(zip);
            ZipEntry e = zf.getEntry(entryName);
            if (e == null) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry cand = en.nextElement();
                    if (cand.getName().endsWith("/" + entryName)) { e = cand; break; }
                }
            }
            if (e == null) return null;
            InputStream in = zf.getInputStream(e);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0 && out.size() < 2_000_000) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } catch (Exception ex) {
            return null;
        } finally {
            if (zf != null) try { zf.close(); } catch (Exception ignored) {}
        }
    }

    public static String readText(File f) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream in = new BufferedInputStream(new FileInputStream(f));
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        } finally { in.close(); }
        return out.toString("UTF-8");
    }

    public static void writeText(File f, String text) throws IOException {
        f.getParentFile().mkdirs();
        OutputStream out = new BufferedOutputStream(new FileOutputStream(f));
        try { out.write(text.getBytes("UTF-8")); }
        finally { out.close(); }
    }

    private static void copy(File src, File dst) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(src));
        OutputStream out = new BufferedOutputStream(new FileOutputStream(dst));
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        } finally { in.close(); out.close(); }
    }
}
