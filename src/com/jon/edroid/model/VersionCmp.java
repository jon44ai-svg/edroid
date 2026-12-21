package com.jon.edroid.model;

/** Compares dotted version strings / git tags: "v1.2.3" > "1.2.2",
 *  numeric segments compared numerically, suffixes (alpha/beta/rc) sort
 *  before the plain release. */
public final class VersionCmp {
    private VersionCmp() {}

    public static int compare(String a, String b) {
        String[] pa = segments(a), pb = segments(b);
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            String sa = i < pa.length ? pa[i] : "0";
            String sb = i < pb.length ? pb[i] : "0";
            int c = compareSegment(sa, sb);
            if (c != 0) return c;
        }
        return 0;
    }

    private static String[] segments(String v) {
        if (v == null) return new String[0];
        v = v.trim();
        // drop any tag prefix before the first digit: "v1.2", "android-v0.3.0",
        // "test-v0.4.2" all reduce to the numeric version.
        int firstDigit = 0;
        while (firstDigit < v.length() && !Character.isDigit(v.charAt(firstDigit))) firstDigit++;
        v = v.substring(firstDigit);
        int cut = v.length();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '+' || c == ' ') { cut = i; break; }
        }
        v = v.substring(0, cut);
        if (v.isEmpty()) return new String[0];
        return v.split("[.\\-_]");
    }

    private static int rank(String s) {
        String l = s.toLowerCase();
        if (l.startsWith("alpha") || l.equals("a")) return 0;
        if (l.startsWith("beta") || l.equals("b")) return 1;
        if (l.startsWith("rc") || l.startsWith("pre")) return 2;
        return 3;
    }

    private static int compareSegment(String a, String b) {
        Long na = num(a), nb = num(b);
        if (na != null && nb != null) return Long.compare(na, nb);
        if (na != null) return 1;   // "1.0" > "1.0-alpha"
        if (nb != null) return -1;
        int ra = rank(a), rb = rank(b);
        if (ra != rb) return Integer.compare(ra, rb);
        return a.compareToIgnoreCase(b);
    }

    private static Long num(String s) {
        if (s.isEmpty()) return null;
        for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return null;
        try { return Long.valueOf(s); } catch (NumberFormatException e) { return null; }
    }

    public static boolean isNewer(String candidate, String current) {
        return compare(candidate, current) > 0;
    }
}
