package com.jon.edroid.net;

import com.jon.edroid.json.Json;
import com.jon.edroid.model.FdroidApp;
import java.io.*;
import java.util.*;

/** An F-Droid repository: entry.json freshness check, gzip index-v2 download
 *  with sha256 verification against entry.json, streaming selective parse
 *  (the full index is ~79 MB / 5150 packages — never loaded whole), and a
 *  compact JSON-lines catalog cache in app-private storage. */
public class FdroidRepo {
    public String baseUrl;               // no trailing slash, e.g. https://f-droid.org/repo
    private final File cacheDir;

    public FdroidRepo(String baseUrl, File cacheDir) {
        this.baseUrl = trimSlash(baseUrl);
        this.cacheDir = cacheDir;
    }

    public static String trimSlash(String u) {
        u = u == null ? "" : u.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    public static class Entry {
        public long timestamp;
        public String indexName = "/index-v2.json";
        public String indexSha256 = "";
        public long indexSize;
        public long numPackages;
    }

    public Entry fetchEntry() throws IOException {
        Map<String, Object> root = Json.asMap(Json.parse(Http.getString(baseUrl + "/entry.json")));
        Entry e = new Entry();
        e.timestamp = Json.asLong(root.get("timestamp"));
        Map<String, Object> idx = Json.asMap(root.get("index"));
        e.indexName = Json.asString(idx.get("name"));
        if (e.indexName.isEmpty()) e.indexName = "/index-v2.json";
        e.indexSha256 = Json.asString(idx.get("sha256"));
        e.indexSize = Json.asLong(idx.get("size"));
        e.numPackages = Json.asLong(idx.get("numPackages"));
        return e;
    }

    private File catalogFile() { return new File(cacheDir, "fdroid-catalog.jsonl"); }
    private File metaFile() { return new File(cacheDir, "fdroid-meta.json"); }

    public Map<String, Object> cachedMeta() {
        try {
            if (!metaFile().exists()) return Collections.emptyMap();
            return Json.asMap(Json.parse(readFile(metaFile())));
        } catch (Exception e) { return Collections.emptyMap(); }
    }

    /** Downloads + parses the index, replacing the cached catalog.
     *  Returns the parsed catalog. */
    public List<FdroidApp> sync(Entry entry, Http.Progress progress) throws IOException {
        cacheDir.mkdirs();
        File indexFile = new File(cacheDir, "index-v2.json.tmp");
        String url = baseUrl + (entry.indexName.startsWith("/") ? entry.indexName : "/" + entry.indexName);
        Http.download(url, indexFile, entry.indexSha256, progress);
        List<FdroidApp> apps;
        InputStream in = new BufferedInputStream(new FileInputStream(indexFile), 65536);
        try { apps = parseIndex(in); } finally { in.close(); }
        indexFile.delete();
        writeCatalog(apps);
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put("repo", baseUrl);
        meta.put("timestamp", entry.timestamp);
        meta.put("numPackages", (long) apps.size());
        meta.put("syncedAt", System.currentTimeMillis());
        writeFile(metaFile(), Json.write(meta));
        return apps;
    }

    public List<FdroidApp> loadCachedCatalog() throws IOException {
        List<FdroidApp> apps = new ArrayList<FdroidApp>();
        if (!catalogFile().exists()) return apps;
        BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(catalogFile()), "UTF-8"), 65536);
        try {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                apps.add(appFromJson(Json.asMap(Json.parse(line))));
            }
        } finally { br.close(); }
        return apps;
    }

    private void writeCatalog(List<FdroidApp> apps) throws IOException {
        File tmp = new File(cacheDir, "fdroid-catalog.jsonl.tmp");
        BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(tmp), "UTF-8"), 65536);
        try {
            for (FdroidApp a : apps) { bw.write(Json.write(appToJson(a))); bw.newLine(); }
        } finally { bw.close(); }
        if (catalogFile().exists()) catalogFile().delete();
        if (!tmp.renameTo(catalogFile())) throw new IOException("cannot store catalog");
    }

    public static Map<String, Object> appToJson(FdroidApp a) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("pkg", a.pkg); m.put("name", a.name); m.put("summary", a.summary);
        m.put("license", a.license); m.put("sourceCode", a.sourceCode);
        m.put("categories", a.categories); m.put("lastUpdated", a.lastUpdated);
        List<Object> vs = new ArrayList<Object>();
        for (FdroidApp.Version v : a.versions) {
            Map<String, Object> vm = new LinkedHashMap<String, Object>();
            vm.put("vn", v.versionName); vm.put("vc", v.versionCode);
            vm.put("file", v.fileName); vm.put("sha", v.sha256);
            vm.put("size", v.size); vm.put("added", v.added); vm.put("signer", v.signerSha256);
            vs.add(vm);
        }
        m.put("versions", vs);
        return m;
    }

    public static FdroidApp appFromJson(Map<String, Object> m) {
        FdroidApp a = new FdroidApp();
        a.pkg = Json.asString(m.get("pkg")); a.name = Json.asString(m.get("name"));
        a.summary = Json.asString(m.get("summary")); a.license = Json.asString(m.get("license"));
        a.sourceCode = Json.asString(m.get("sourceCode")); a.categories = Json.asString(m.get("categories"));
        a.lastUpdated = Json.asLong(m.get("lastUpdated"));
        for (Object o : Json.asList(m.get("versions"))) {
            Map<String, Object> vm = Json.asMap(o);
            FdroidApp.Version v = new FdroidApp.Version();
            v.versionName = Json.asString(vm.get("vn")); v.versionCode = Json.asLong(vm.get("vc"));
            v.fileName = Json.asString(vm.get("file")); v.sha256 = Json.asString(vm.get("sha"));
            v.size = Json.asLong(vm.get("size")); v.added = Json.asLong(vm.get("added"));
            v.signerSha256 = Json.asString(vm.get("signer"));
            a.versions.add(v);
        }
        a.sortVersionsDesc();
        return a;
    }

    public String apkUrl(FdroidApp.Version v) {
        return baseUrl + (v.fileName.startsWith("/") ? v.fileName : "/" + v.fileName);
    }

    public static List<FdroidApp> search(List<FdroidApp> catalog, String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase();
        List<FdroidApp> out = new ArrayList<FdroidApp>();
        for (FdroidApp a : catalog) {
            if (q.isEmpty() || a.name.toLowerCase().contains(q)
                    || a.pkg.toLowerCase().contains(q)
                    || a.summary.toLowerCase().contains(q)) {
                out.add(a);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    // ---- streaming index-v2 parser (selective; skips descriptions, icons,
    //      screenshots, permissions, source tarballs, ...) ----

    public static List<FdroidApp> parseIndex(InputStream in) throws IOException {
        Json.Reader r = new Json.Reader(in);
        List<FdroidApp> apps = new ArrayList<FdroidApp>();
        r.expect('{');
        if (r.consume('}')) return apps;
        while (true) {
            String key = r.readString(); r.expect(':');
            if (key.equals("packages")) parsePackages(r, apps);
            else r.skipValue();
            if (r.consume('}')) break;
            r.expect(',');
        }
        for (FdroidApp a : apps) a.sortVersionsDesc();
        Collections.sort(apps, new Comparator<FdroidApp>() {
            public int compare(FdroidApp a, FdroidApp b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return apps;
    }

    private static void parsePackages(Json.Reader r, List<FdroidApp> apps) throws IOException {
        r.expect('{');
        if (r.consume('}')) return;
        while (true) {
            String pkg = r.readString(); r.expect(':');
            FdroidApp app = new FdroidApp();
            app.pkg = pkg;
            parsePackage(r, app);
            if (app.name.isEmpty()) app.name = pkg;
            if (!app.versions.isEmpty()) apps.add(app);
            if (r.consume('}')) return;
            r.expect(',');
        }
    }

    private static void parsePackage(Json.Reader r, FdroidApp app) throws IOException {
        r.expect('{');
        if (r.consume('}')) return;
        while (true) {
            String key = r.readString(); r.expect(':');
            if (key.equals("metadata")) parseMetadata(r, app);
            else if (key.equals("versions")) parseVersions(r, app);
            else r.skipValue();
            if (r.consume('}')) return;
            r.expect(',');
        }
    }

    private static void parseMetadata(Json.Reader r, FdroidApp app) throws IOException {
        r.expect('{');
        if (r.consume('}')) return;
        while (true) {
            String key = r.readString(); r.expect(':');
            if (key.equals("name")) app.name = readLocalized(r);
            else if (key.equals("summary")) app.summary = readLocalized(r);
            else if (key.equals("license")) app.license = readStringOrSkip(r);
            else if (key.equals("sourceCode")) app.sourceCode = readStringOrSkip(r);
            else if (key.equals("lastUpdated")) app.lastUpdated = readLongOrSkip(r);
            else if (key.equals("categories")) app.categories = readStringArray(r);
            else r.skipValue();
            if (r.consume('}')) return;
            r.expect(',');
        }
    }

    /** {"en-US": "...", "de": "..."} -> en-US, else en, else first value. */
    private static String readLocalized(Json.Reader r) throws IOException {
        if (r.peek() == '"') return r.readString();
        if (r.peek() != '{') { r.skipValue(); return ""; }
        r.next();
        String enUs = null, en = null, first = null;
        if (!r.consume('}')) {
            while (true) {
                String lang = r.readString(); r.expect(':');
                String val = r.peek() == '"' ? r.readString() : null;
                if (val == null) r.skipValue();
                else {
                    if (first == null) first = val;
                    if (lang.equals("en-US")) enUs = val;
                    else if (lang.startsWith("en")) en = val;
                }
                if (r.consume('}')) break;
                r.expect(',');
            }
        }
        return enUs != null ? enUs : en != null ? en : first != null ? first : "";
    }

    private static String readStringOrSkip(Json.Reader r) throws IOException {
        if (r.peek() == '"') return r.readString();
        r.skipValue();
        return "";
    }

    private static long readLongOrSkip(Json.Reader r) throws IOException {
        int c = r.peek();
        if (c == '-' || (c >= '0' && c <= '9')) return r.readLong();
        r.skipValue();
        return 0;
    }

    private static String readStringArray(Json.Reader r) throws IOException {
        if (r.peek() != '[') { r.skipValue(); return ""; }
        r.next();
        StringBuilder sb = new StringBuilder();
        if (!r.consume(']')) {
            while (true) {
                if (r.peek() == '"') {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(r.readString());
                } else r.skipValue();
                if (r.consume(']')) break;
                r.expect(',');
            }
        }
        return sb.toString();
    }

    private static void parseVersions(Json.Reader r, FdroidApp app) throws IOException {
        r.expect('{');
        if (r.consume('}')) return;
        while (true) {
            r.readString(); r.expect(':');   // key = apk sha256
            FdroidApp.Version v = new FdroidApp.Version();
            parseVersion(r, v);
            if (!v.fileName.isEmpty() && v.versionCode > 0) app.versions.add(v);
            if (r.consume('}')) return;
            r.expect(',');
        }
    }

    private static void parseVersion(Json.Reader r, FdroidApp.Version v) throws IOException {
        r.expect('{');
        if (r.consume('}')) return;
        while (true) {
            String key = r.readString(); r.expect(':');
            if (key.equals("added")) v.added = readLongOrSkip(r);
            else if (key.equals("file")) parseFileBlock(r, v);
            else if (key.equals("manifest")) parseManifest(r, v);
            else r.skipValue();
            if (r.consume('}')) return;
            r.expect(',');
        }
    }

    private static void parseFileBlock(Json.Reader r, FdroidApp.Version v) throws IOException {
        r.expect('{');
        if (r.consume('}')) return;
        while (true) {
            String key = r.readString(); r.expect(':');
            if (key.equals("name")) v.fileName = readStringOrSkip(r);
            else if (key.equals("sha256")) v.sha256 = readStringOrSkip(r);
            else if (key.equals("size")) v.size = readLongOrSkip(r);
            else r.skipValue();
            if (r.consume('}')) return;
            r.expect(',');
        }
    }

    private static void parseManifest(Json.Reader r, FdroidApp.Version v) throws IOException {
        r.expect('{');
        if (r.consume('}')) return;
        while (true) {
            String key = r.readString(); r.expect(':');
            if (key.equals("versionName")) v.versionName = readStringOrSkip(r);
            else if (key.equals("versionCode")) v.versionCode = readLongOrSkip(r);
            else if (key.equals("signer")) v.signerSha256 = parseSigner(r);
            else r.skipValue();
            if (r.consume('}')) return;
            r.expect(',');
        }
    }

    private static String parseSigner(Json.Reader r) throws IOException {
        String first = "";
        if (r.peek() != '{') { r.skipValue(); return ""; }
        r.next();
        if (r.consume('}')) return "";
        while (true) {
            String key = r.readString(); r.expect(':');
            if (key.equals("sha256") && r.peek() == '[') {
                r.next();
                if (!r.consume(']')) {
                    while (true) {
                        if (r.peek() == '"') {
                            String s = r.readString();
                            if (first.isEmpty()) first = s;
                        } else r.skipValue();
                        if (r.consume(']')) break;
                        r.expect(',');
                    }
                }
            } else r.skipValue();
            if (r.consume('}')) return first;
            r.expect(',');
        }
    }

    static String readFile(File f) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(f));
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally { in.close(); }
    }

    static void writeFile(File f, String s) throws IOException {
        OutputStream out = new BufferedOutputStream(new FileOutputStream(f));
        try { out.write(s.getBytes("UTF-8")); } finally { out.close(); }
    }
}
