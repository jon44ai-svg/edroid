package com.jon.edroid.model;

import java.util.*;

public final class Github {
    private Github() {}

    public static class Repo {
        public String name = "", fullName = "", description = "", language = "", cloneUrl = "", pushedAt = "";
        public boolean fork;
    }

    public static class Release {
        public String tag = "", name = "", publishedAt = "", htmlUrl = "";
        public boolean prerelease;
        public final List<Asset> assets = new ArrayList<Asset>();
    }

    public static class Asset {
        public String name = "", downloadUrl = "";
        public long size = 0;
        public boolean isApk() { return name.toLowerCase().endsWith(".apk"); }
        public boolean isZip() { return name.toLowerCase().endsWith(".zip"); }
    }
}
