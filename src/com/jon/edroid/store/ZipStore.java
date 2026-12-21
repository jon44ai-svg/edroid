package com.jon.edroid.store;

import android.content.Context;
import com.jon.edroid.model.Names;
import com.jon.edroid.net.Http;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Zip files kept in app-private storage: the zips Quill sends Jon, GitHub
 *  release .zip assets, source archives to compile in Termux. */
public class ZipStore {
    public final File dir;

    public static class ZipEntry {
        public File file;
        public String name = "";
        public long size = 0;
        public String sha256 = "";
        public long addedAt = 0;
    }

    public ZipStore(Context ctx) {
        dir = new File(ctx.getFilesDir(), "zips");
        dir.mkdirs();
    }

    public ZipEntry importZip(InputStream in, String displayName) throws IOException {
        String name = Names.sanitize(displayName == null || displayName.isEmpty() ? "archive.zip" : displayName);
        if (!name.toLowerCase().endsWith(".zip")) name += ".zip";
        File dest = new File(dir, name);
        File tmp = new File(dir, name + ".tmp");
        try {
            Library.copy(in, tmp);
            // validate it really is a zip before keeping it
            ZipFile zf = new ZipFile(tmp);
            zf.close();
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) throw new IOException("cannot store " + name);
        } finally { if (tmp.exists()) tmp.delete(); }
        return describe(dest);
    }

    public ZipEntry describe(File f) throws IOException {
        ZipEntry e = new ZipEntry();
        e.file = f; e.name = f.getName(); e.size = f.length();
        e.addedAt = f.lastModified();
        e.sha256 = Http.sha256Hex(f);
        return e;
    }

    public List<ZipEntry> list() {
        List<ZipEntry> out = new ArrayList<ZipEntry>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.getName().toLowerCase().endsWith(".zip")) continue;
            try { out.add(describe(f)); } catch (IOException ignored) {}
        }
        Collections.sort(out, new Comparator<ZipEntry>() {
            public int compare(ZipEntry a, ZipEntry b) { return Long.compare(b.addedAt, a.addedAt); }
        });
        return out;
    }

    public List<String> contents(File zip, int limit) throws IOException {
        List<String> out = new ArrayList<String>();
        ZipFile zf = new ZipFile(zip);
        try {
            Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
            int total = 0;
            while (en.hasMoreElements()) {
                java.util.zip.ZipEntry ze = en.nextElement();
                total++;
                if (out.size() < limit)
                    out.add(ze.getName() + (ze.isDirectory() ? "" : "  (" + Names.humanSize(ze.getSize()) + ")"));
            }
            if (total > limit) out.add("… and " + (total - limit) + " more entries (" + total + " total)");
        } finally { zf.close(); }
        return out;
    }

    public void delete(ZipEntry e) { if (e.file != null) e.file.delete(); }
}
