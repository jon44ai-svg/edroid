package com.jon.edroid.net;

import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.zip.GZIPInputStream;

/** Small HTTP client: GET text, download-to-file with progress + sha256. */
public final class Http {
    private Http() {}

    public interface Progress { void onProgress(long done, long total); }

    public static class HttpError extends IOException {
        public final int code;
        public HttpError(int code, String url) { super("HTTP " + code + " for " + url); this.code = code; }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "eDroid/1.0.0 (Android; APK manager)");
        c.setInstanceFollowRedirects(true);
        return c;
    }

    public static String getString(String url) throws IOException {
        HttpURLConnection c = open(url);
        c.setRequestProperty("Accept", "application/json");
        // GitHub API answers carry Cache-Control: max-age=60; without
        // this a just-published release can stay invisible for a
        // minute even after a refetch (v1.1.1).
        c.setUseCaches(false);
        c.setRequestProperty("Cache-Control", "no-cache");
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) throw new HttpError(code, url);
        InputStream in = new BufferedInputStream(c.getInputStream());
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally { in.close(); c.disconnect(); }
    }

    /** Downloads url to dest (via dest.part, renamed on success). Accepts gzip
     *  transfer encoding and transparently decompresses. Returns sha256 of the
     *  stored (decompressed) bytes. If expectedSha256 is non-empty and differs,
     *  deletes the file and throws. */
    public static String download(String url, File dest, String expectedSha256, Progress progress)
            throws IOException {
        HttpURLConnection c = open(url);
        c.setRequestProperty("Accept-Encoding", "gzip");
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) throw new HttpError(code, url);
        long total = c.getContentLengthLong();
        InputStream raw = new BufferedInputStream(c.getInputStream(), 65536);
        String enc = c.getContentEncoding();
        InputStream in = (enc != null && enc.toLowerCase().contains("gzip"))
                ? new GZIPInputStream(raw, 65536) : raw;
        File part = new File(dest.getParentFile(), dest.getName() + ".part");
        MessageDigest md = sha256();
        long done = 0, lastReport = 0;
        try {
            OutputStream out = new BufferedOutputStream(new FileOutputStream(part), 65536);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    done += n;
                    if (progress != null && done - lastReport > 262144) {
                        lastReport = done;
                        progress.onProgress(done, total);
                    }
                }
            } finally { out.close(); }
        } finally { in.close(); c.disconnect(); }
        String sha = hex(md.digest());
        if (expectedSha256 != null && !expectedSha256.isEmpty()
                && !sha.equalsIgnoreCase(expectedSha256)) {
            part.delete();
            throw new IOException("sha256 mismatch for " + dest.getName()
                    + "\n expected " + expectedSha256 + "\n got      " + sha);
        }
        if (dest.exists()) dest.delete();
        if (!part.renameTo(dest)) throw new IOException("cannot move " + part + " -> " + dest);
        if (progress != null) progress.onProgress(done, done);
        return sha;
    }

    public static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static String sha256Hex(File f) throws IOException {
        MessageDigest md = sha256();
        InputStream in = new BufferedInputStream(new FileInputStream(f), 65536);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) md.update(buf, 0, n);
        } finally { in.close(); }
        return hex(md.digest());
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }
}
