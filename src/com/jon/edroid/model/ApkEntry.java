package com.jon.edroid.model;

import java.io.File;

/** One APK file kept in the library, with its sidecar metadata. */
public class ApkEntry {
    public File file;
    public String fileName = "";
    public String pkg = "";
    public String label = "";
    public String versionName = "";
    public long versionCode = 0;
    public long size = 0;
    public String sha256 = "";
    public String signerSha256 = "";
    public String source = "";       // e.g. "F-Droid", "GitHub jon44ai-svg/mc-mobile test-v0.4.2", "Import"
    public long addedAt = 0;
}
