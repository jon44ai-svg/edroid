package com.jon.edroid.model;

import java.util.*;

public class FdroidApp {
    public String pkg = "";
    public String name = "";
    public String summary = "";
    public String license = "";
    public String sourceCode = "";
    public String categories = "";
    public long lastUpdated = 0;
    public final List<Version> versions = new ArrayList<Version>();

    public static class Version {
        public String versionName = "";
        public long versionCode = 0;
        public String fileName = "";   // e.g. /org.fdroid.fdroid_2001001.apk
        public String sha256 = "";
        public long size = 0;
        public long added = 0;
        public String signerSha256 = "";
    }

    public Version latest() {
        Version best = null;
        for (Version v : versions)
            if (best == null || v.versionCode > best.versionCode) best = v;
        return best;
    }

    public void sortVersionsDesc() {
        Collections.sort(versions, new Comparator<Version>() {
            public int compare(Version a, Version b) { return Long.compare(b.versionCode, a.versionCode); }
        });
    }
}
