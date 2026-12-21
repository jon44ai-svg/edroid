package com.jon.edroid.model;

/** Canonical file naming + sanitising. Pure functions, JVM-tested. */
public final class Names {
    private Names() {}

    public static String sanitize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == '_' || c == '+') sb.append(c);
            else sb.append('_');
        }
        String out = sb.toString();
        while (out.startsWith(".")) out = out.substring(1);
        return out.isEmpty() ? "file" : out;
    }

    /** pkg_versionName_versionCode.apk */
    public static String canonicalApk(String pkg, String versionName, long versionCode) {
        return sanitize(pkg) + "_" + sanitize(versionName == null || versionName.isEmpty() ? "0" : versionName)
                + "_" + versionCode + ".apk";
    }

    /** Repo/job name from a git URL or zip name: last path segment, no .git/.zip. */
    public static String jobName(String urlOrName) {
        String s = urlOrName == null ? "" : urlOrName.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && slash < 0) s = s.substring(colon + 1);
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        if (s.toLowerCase().endsWith(".zip")) s = s.substring(0, s.length() - 4);
        return sanitize(s);
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] u = {"KB", "MB", "GB"};
        double v = bytes;
        int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format("%.1f %s", v, u[i]);
    }

    public static String shortSha(String sha) {
        return sha == null || sha.length() <= 12 ? (sha == null ? "" : sha) : sha.substring(0, 12) + "…";
    }
}
