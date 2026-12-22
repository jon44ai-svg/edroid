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

    /**
     * Canonical stored name for an imported zip.
     *
     * Android/browser downloads rename repeated files by appending a
     * duplicate counter before the extension, e.g.
     * "grayjay-pitch-phone (5).zip". That counter is not part of the
     * archive's identity: strip it (including the "__5_" form produced
     * when older eDroid versions sanitised the parentheses) so the same
     * logical zip always lands under the same name, build job and cache.
     * A real version in the name is preserved:
     * "grayjay-pitch-phone-v0.7 (1).zip" -> "grayjay-pitch-phone-v0.7.zip".
     *
     * R27: renamed Grayjay fork packages are recognised too. A file
     * manager / share sheet turned "grayjay-pitch-phone-v0.7.5.zip"
     * into "Grayjay v0.7.5 zip.zip" (stored "Grayjay_v0.7.5_zip.zip"),
     * which named a fresh job and a fresh, cold build tree instead of
     * the warm grayjay-pitch-phone tree. Any case/separator spelling
     * of grayjay + optional pitch/phone tokens + vX.Y[.Z] + optional
     * trailing "zip" token + optional duplicate counter maps back to
     * "grayjay-pitch-phone-vX.Y[.Z].zip". Names with any other word
     * (upstream "grayjay-android", "grayjay-foo-v1.2", every
     * non-Grayjay zip) are untouched apart from the counter strip.
     */
    public static String canonicalZipName(String displayName) {
        String s = displayName == null ? "" : displayName.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        if (s.isEmpty()) return "archive.zip";
        String grayjay = grayjayCanonicalBase(s);
        if (grayjay != null) return grayjay + ".zip";
        if (s.toLowerCase().endsWith(".zip")) s = s.substring(0, s.length() - 4);
        s = stripDuplicateSuffix(s);
        String base = sanitize(s);
        if (base.isEmpty() || base.equals("file")) base = "archive";
        return base + ".zip";
    }

    /**
     * R27: canonical Grayjay fork base name ("grayjay-pitch-phone" or
     * "grayjay-pitch-phone-vX.Y[.Z]") for a recognised spelling, else
     * null. Recognised: first token "grayjay" (any case, space /
     * underscore / hyphen separators), then only pitch/phone tokens
     * (either, both, or neither), one version token vX.Y[.Z] (bare
     * X.Y[.Z] also accepted), an optional trailing "zip" token, and
     * duplicate counters ("(1)", "__1_"). A version is required unless
     * a pitch/phone token is present, so plain upstream "grayjay.zip"
     * is NOT claimed as the fork. Any other token rejects the name.
     */
    static String grayjayCanonicalBase(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1).trim();
        // Extension(s) and end duplicate counters, in any order:
        // "Grayjay v0.7.5 zip (1).zip", "grayjay...-v0.7.5.zip.zip".
        while (true) {
            String t = stripDuplicateSuffix(s);
            if (t.toLowerCase().endsWith(".zip"))
                t = t.substring(0, t.length() - 4).trim();
            if (t.equals(s)) break;
            s = t;
        }
        if (s.isEmpty()) return null;
        String[] parts = s.toLowerCase().split("[-_\\s]+");
        java.util.List<String> tokens = new java.util.ArrayList<String>();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            // Separator-less spellings of the known words.
            if (p.equals("grayjaypitchphone")) {
                tokens.add("grayjay"); tokens.add("pitch"); tokens.add("phone");
            } else if (p.equals("grayjaypitch")) {
                tokens.add("grayjay"); tokens.add("pitch");
            } else if (p.equals("pitchphone")) {
                tokens.add("pitch"); tokens.add("phone");
            } else {
                tokens.add(p);
            }
        }
        if (tokens.isEmpty() || !tokens.get(0).equals("grayjay")) return null;
        boolean pitchOrPhone = false;
        String version = null;
        for (int i = 1; i < tokens.size(); i++) {
            String tok = tokens.get(i);
            // Counter glued to a token: "v0.7.5(1)", "zip(2)".
            tok = stripDuplicateSuffix(tok);
            while (tok.endsWith(".zip")) tok = tok.substring(0, tok.length() - 4);
            if (tok.equals("pitch") || tok.equals("phone")) {
                pitchOrPhone = true;
            } else if (tok.equals("zip")) {
                // Optional trailing "zip" word from a renamed download.
            } else if (isDuplicateCounterToken(tok)) {
                // "(1)" mid-name; a bare 1-3 digit token is the
                // sanitised "__1_" form, only trusted after a version
                // (before one it could be a meaningful number).
                if (tok.charAt(0) != '(' && version == null) return null;
            } else if (isVersionToken(tok)) {
                if (version != null) return null;
                version = tok.startsWith("v") ? tok : "v" + tok;
            } else {
                return null;
            }
        }
        if (version == null && !pitchOrPhone) return null;
        return "grayjay-pitch-phone" + (version == null ? "" : "-" + version);
    }

    /** "(1)" / "1" download-duplicate counter token (1-3 digits). */
    private static boolean isDuplicateCounterToken(String tok) {
        String digits = tok;
        if (digits.startsWith("(") && digits.endsWith(")") && digits.length() > 2)
            digits = digits.substring(1, digits.length() - 1);
        return isAllDigits(digits);
    }

    /** vX.Y[.Z] (a fourth component is preserved too), or bare X.Y[.Z]. */
    private static boolean isVersionToken(String tok) {
        String v = tok.startsWith("v") ? tok.substring(1) : tok;
        String[] nums = v.split("\\.", -1);
        if (nums.length < 2 || nums.length > 4) return false;
        for (String n : nums) {
            if (n.isEmpty() || n.length() > 4) return false;
            for (int i = 0; i < n.length(); i++)
                if (!Character.isDigit(n.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Remove trailing download-duplicate counters: "name (5)",
     * "name(5)", repeated "name (5) (6)", and eDroid's old sanitised
     * spelling "name__5_". Only a counter at the very end is removed;
     * meaningful parenthesised text elsewhere is left alone.
     */
    public static String stripDuplicateSuffix(String base) {
        String s = base == null ? "" : base;
        while (true) {
            String t = s.trim();
            if (t.endsWith(")")) {
                int open = t.lastIndexOf('(');
                if (open > 0 && isAllDigits(t.substring(open + 1, t.length() - 1))) {
                    s = t.substring(0, open);
                    continue;
                }
            }
            // Old eDroid stored "name (5).zip" as "name__5_.zip":
            // space -> '_', '(' -> '_', ')' -> '_'.
            if (t.endsWith("_")) {
                int i = t.length() - 2;
                while (i >= 0 && Character.isDigit(t.charAt(i))) i--;
                int digits = (t.length() - 2) - i;
                if (digits > 0 && digits <= 3 && i >= 1
                        && t.charAt(i) == '_' && t.charAt(i - 1) == '_') {
                    s = t.substring(0, i - 1);
                    continue;
                }
            }
            return t;
        }
    }

    private static boolean isAllDigits(String s) {
        // Download counters are small; do not eat a meaningful "(2026)".
        if (s.isEmpty() || s.length() > 3) return false;
        for (int i = 0; i < s.length(); i++)
            if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    /**
     * R23.5 suggested target path for an uploaded replacement file.
     * Downloads rename repeats with a duplicate counter
     * ("build-on-phone (4).sh"); the counter is not part of the file's
     * identity in the build tree, so the suggested target strips it
     * ("build-on-phone.sh") while the display name keeps the original.
     * Extension and meaningful parenthesised text are preserved.
     */
    public static String canonicalReplacementTarget(String pickedName) {
        String s = pickedName == null ? "" : pickedName.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        if (s.isEmpty()) return "";
        int dot = s.lastIndexOf('.');
        String base = dot > 0 ? s.substring(0, dot) : s;
        String ext = dot > 0 ? s.substring(dot) : "";
        return stripDuplicateSuffix(base) + ext;
    }

    /** Repo/job name from a git URL or zip name: last path segment, no .git/.zip.
     *  Zip duplicate counters (" (5)" / "__5_") are stripped so the build
     *  directory, patch store and extraction cache stay stable. R27:
     *  renamed Grayjay spellings ("Grayjay v0.7.5 zip.zip") map to the
     *  canonical job "grayjay-pitch-phone-v0.7.5" as well, so patch
     *  dirs / history / logs follow the zip even for a copy stored
     *  under the bad name before this fix. */
    public static String jobName(String urlOrName) {
        String s = urlOrName == null ? "" : urlOrName.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && slash < 0) s = s.substring(colon + 1);
        String grayjay = grayjayCanonicalBase(s);
        if (grayjay != null) return grayjay;
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        if (s.toLowerCase().endsWith(".zip")) s = s.substring(0, s.length() - 4);
        return sanitize(stripDuplicateSuffix(s));
    }

    /**
     * R26: stable build-tree name for a job: strip a trailing version
     * suffix ("-v0.7.4", "-v2", "_v1.0") so every version of the same
     * app builds in ONE persistent tree and Gradle/Kotlin incremental
     * state (app/build, .gradle) survives across versions. Previously
     * the dir was named after the versioned zip, so each new version
     * extracted fresh and recompiled everything. A name without a
     * version suffix is returned unchanged; the base must be non-empty.
     */
    public static String stableBuildName(String job) {
        // R27: a renamed Grayjay job ("Grayjay_v0.7.5_zip") still
        // builds in the one warm grayjay-pitch-phone tree.
        if (grayjayCanonicalBase(job) != null) return "grayjay-pitch-phone";
        String s = job == null ? "" : job.trim();
        int i = s.length();
        // Trailing version digits/dots: 0.7.4 / 2 / 1.0.
        while (i > 0 && (Character.isDigit(s.charAt(i - 1)) || s.charAt(i - 1) == '.')) i--;
        if (i == s.length() || i == 0) return s;           // no trailing version
        if (!Character.isDigit(s.charAt(s.length() - 1))) return s;
        int v = i - 1;
        if (v < 1 || (s.charAt(v) != 'v' && s.charAt(v) != 'V')) return s;
        int sep = v - 1;
        if (s.charAt(sep) != '-' && s.charAt(sep) != '_' && s.charAt(sep) != '.') return s;
        String base = s.substring(0, sep);
        return base.isEmpty() ? s : base;
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] u = {"KB", "MB", "GB"};
        double v = bytes;
        int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format("%.1f %s", v, u[i]);
    }

    /** 0s, 45s, 12m 05s, 1h 03m 09s — live build elapsed/duration. */
    public static String humanDuration(long ms) {
        long secs = Math.max(0, ms / 1000);
        long h = secs / 3600, m = (secs % 3600) / 60, s = secs % 60;
        if (h > 0) return h + "h " + pad2(m) + "m " + pad2(s) + "s";
        if (m > 0) return m + "m " + pad2(s) + "s";
        return s + "s";
    }

    private static String pad2(long v) { return v < 10 ? "0" + v : "" + v; }

    public static String shortSha(String sha) {
        return sha == null || sha.length() <= 12 ? (sha == null ? "" : sha) : sha.substring(0, 12) + "…";
    }
}
