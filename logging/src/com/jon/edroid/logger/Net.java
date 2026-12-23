package com.jon.edroid.logger;

import com.jon.edroid.json.Json;
import com.jon.edroid.logging.LoggingConfig;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;

/** Tiny HTTPS client for Logger: logging-config hot update + self-update
 *  from jon44ai-svg/edroid releases (logger-v* tags only, so Logger and
 *  eDroid manager update on independent cadences — R30). */
public final class Net {
    private Net() {}
    static final String OWNER = "jon44ai-svg";
    static final String REPO = "edroid";

    public static String getString(String url, String accept) throws IOException {
        HttpURLConnection c = open(url, accept);
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? c.getInputStream() : c.getErrorStream();
            String body = readAll(in);
            if (code < 200 || code >= 300)
                throw new IOException("HTTP " + code + " for " + url);
            return body;
        } finally { c.disconnect(); }
    }

    public static void download(String url, File out) throws IOException {
        HttpURLConnection c = open(url, null);
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            InputStream in = new BufferedInputStream(c.getInputStream(), 65536);
            OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 65536);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            } finally { os.close(); in.close(); }
        } finally { c.disconnect(); }
    }

    private static HttpURLConnection open(String url, String accept) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "eDroid-Logger/" + ReportStore.VERSION);
        if (accept != null) c.setRequestProperty("Accept", accept);
        return c;
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    /** Fetch + cache the hot-updatable logging config. Returns the new
     *  config; throws on network/validation failure (cache untouched). */
    public static LoggingConfig updateConfig(ReportStore store) throws IOException {
        String text = getString(LoggingConfig.CONFIG_URL,
                "application/vnd.github.raw+json");
        LoggingConfig cfg = LoggingConfig.parse(text);
        store.saveConfig(text);
        store.log("logging config updated to v" + cfg.version
                + " (" + cfg.updatedAt + ")");
        return cfg;
    }

    public static final class Release {
        public String tag = "", assetName = "", downloadUrl = "";
        public long assetSize = 0;
    }

    /** Newest logger-v* release with an edroid-logger.apk asset, or null.
     *  eDroid manager releases (vX.Y.Z) are deliberately ignored here. */
    public static Release latestLoggerRelease() throws IOException {
        String url = "https://api.github.com/repos/" + OWNER + "/" + REPO
                + "/releases?per_page=30";
        Object parsed = Json.parse(getString(url, "application/vnd.github+json"));
        Release best = null;
        for (Object o : Json.asList(parsed)) {
            Map<String, Object> m = Json.asMap(o);
            if (m == null) continue;
            String tag = Json.asString(m.get("tag_name"));
            if (!tag.startsWith("logger-v")) continue;
            if (Boolean.TRUE.equals(m.get("prerelease"))) continue;
            for (Object ao : Json.asList(m.get("assets"))) {
                Map<String, Object> a = Json.asMap(ao);
                if (a == null) continue;
                if (!"edroid-logger.apk".equals(Json.asString(a.get("name"))))
                    continue;
                Release r = new Release();
                r.tag = tag;
                r.assetName = "edroid-logger.apk";
                r.downloadUrl = Json.asString(a.get("browser_download_url"));
                r.assetSize = Json.asLong(a.get("size"));
                if (best == null || compareVersions(tag, best.tag) > 0) best = r;
            }
        }
        return best;
    }

    /** Numeric dotted compare, tag prefixes ignored ("logger-v1.2" > "1.1.9"). */
    public static int compareVersions(String a, String b) {
        int[] pa = nums(a), pb = nums(b);
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? pa[i] : 0;
            int y = i < pb.length ? pb[i] : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private static int[] nums(String v) {
        if (v == null) return new int[0];
        int i = 0;
        while (i < v.length() && !Character.isDigit(v.charAt(i))) i++;
        String[] parts = v.substring(i).split("[^0-9]+");
        List<Integer> out = new ArrayList<Integer>();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            try { out.add(Integer.valueOf(p)); } catch (Exception ignored) {}
            if (out.size() >= 4) break;
        }
        int[] r = new int[out.size()];
        for (int k = 0; k < r.length; k++) r[k] = out.get(k);
        return r;
    }
}
