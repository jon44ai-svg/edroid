package com.jon.edroid.logger;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import com.jon.edroid.json.Json;
import com.jon.edroid.logging.BugReport;
import com.jon.edroid.logging.BundleBuilder;
import java.io.*;
import java.util.*;

/** Pulls fresh eDroid logs at send time (R30) through eDroid's
 *  signature-permission provider (com.jon.edroid.logs) and wraps the raw
 *  events into the edroid.log/1 JSONL bundle format. Only apps signed
 *  with Jon's key can read it. Failure is non-fatal: the bug bundle
 *  still sends, with the reason recorded in the manifest. */
public final class LogFetcher {
    private LogFetcher() {}
    public static final Uri META = Uri.parse("content://com.jon.edroid.logs/meta");
    public static final Uri EVENTS = Uri.parse("content://com.jon.edroid.logs/events");

    public static final class Result {
        public File file;          // wrapped edroid.log/1 jsonl, or null
        public String status = ""; // human line for the composer
        public int events = 0, errors = 0;
    }

    public static Result fetch(Context ctx, ReportStore store, File outFile) {
        Result r = new Result();
        Map<String, Object> app = new LinkedHashMap<String, Object>();
        app.put("name", "eDroid");
        app.put("package", "com.jon.edroid");
        try {
            Cursor c = ctx.getContentResolver().query(META, null, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        int vi = c.getColumnIndex("app_version");
                        int ci = c.getColumnIndex("version_code");
                        if (vi >= 0) app.put("version", c.getString(vi));
                        if (ci >= 0) app.put("version_code", c.getLong(ci));
                    }
                } finally { c.close(); }
            }
        } catch (Exception e) {
            r.status = "eDroid logs unavailable: " + shortErr(e)
                    + " (update eDroid to v1.1.0+ for log pull)";
            store.log("log fetch meta failed: " + e);
            return r;
        }
        try {
            InputStream in = ctx.getContentResolver().openInputStream(EVENTS);
            if (in == null) throw new IOException("provider returned no stream");
            String eventsText;
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                eventsText = out.toString("UTF-8");
            } finally { in.close(); }

            Map<String, Object> header = new LinkedHashMap<String, Object>();
            header.put("schema", "edroid.log/1");
            header.put("type", "header");
            header.put("exported_at", BugReport.iso(System.currentTimeMillis()));
            header.put("exported_by", "eDroid Logger " + ReportStore.VERSION);
            header.put("app", app);
            header.put("device", store.deviceInfo());
            StringBuilder sb = new StringBuilder();
            sb.append(Json.write(header)).append("\n");
            int warnings = 0;
            for (String line : eventsText.split("\n")) {
                if (line.trim().isEmpty()) continue;
                r.events++;
                if (line.contains("\"level\":\"error\"")) r.errors++;
                else if (line.contains("\"level\":\"warn\"")) warnings++;
                sb.append(line).append("\n");
            }
            Map<String, Object> footer = new LinkedHashMap<String, Object>();
            footer.put("type", "footer");
            footer.put("events", r.events);
            footer.put("errors", r.errors);
            footer.put("warnings", warnings);
            sb.append(Json.write(footer)).append("\n");
            BundleBuilder.writeText(outFile, sb.toString());
            r.file = outFile;
            r.status = "eDroid logs: " + r.events + " events, " + r.errors
                    + " errors (pulled fresh at send)";
            store.log("log fetch ok: " + r.status);
            return r;
        } catch (Exception e) {
            r.status = "eDroid logs unavailable: " + shortErr(e);
            store.log("log fetch failed: " + e);
            return r;
        }
    }

    private static String shortErr(Exception e) {
        String s = String.valueOf(e.getMessage());
        if (s == null || s.equals("null") || s.isEmpty())
            s = e.getClass().getSimpleName();
        return s.length() > 120 ? s.substring(0, 120) : s;
    }
}
