package com.jon.edroid.store;

import com.jon.edroid.json.Json;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Builds the log export bundle Jon sends to Quill. Schema `edroid.log/1`:
 *  JSON Lines (.jsonl), UTF-8, one object per line —
 *    line 1      {"schema":"edroid.log/1","type":"header","exported_at":ISO8601,
 *                 "app":{...},"device":{...},"termux":{...},"state":{...}}
 *    lines 2..n  {"type":"event","ts":ISO8601,"seq":N,"session":"…",
 *                 "level":"info|warn|error","cat":"…","msg":"…","data":{…}?}
 *    last line   {"type":"footer","events":N,"errors":N,"warnings":N}
 *  Parse with any JSONL reader; grep `"level":"error"` for failures.
 *  Pure Java (no Android), JVM-testable. */
public final class LogExport {
    private LogExport() {}
    public static final String SCHEMA = "edroid.log/1";

    public static String fileName() {
        return "edroid-logs-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date()) + ".jsonl";
    }

    /** header: caller-supplied app/device/termux/state maps; schema, type and
     *  exported_at are set here. Returns {events, errors, warnings}. */
    public static int[] export(File eventsFile, File outFile,
                               Map<String, Object> header) throws IOException {
        Map<String, Object> h = new LinkedHashMap<String, Object>();
        h.put("schema", SCHEMA);
        h.put("type", "header");
        h.put("exported_at", LogStore.isoNow());
        h.putAll(header);

        int events = 0, errors = 0, warnings = 0;
        Writer w = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(outFile), "UTF-8"));
        try {
            w.write(Json.write(h));
            w.write("\n");
            if (eventsFile != null && eventsFile.exists()) {
                BufferedReader r = new BufferedReader(new InputStreamReader(
                        new FileInputStream(eventsFile), "UTF-8"));
                try {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (line.trim().isEmpty()) continue;
                        events++;
                        if (line.contains("\"level\":\"error\"")) errors++;
                        else if (line.contains("\"level\":\"warn\"")) warnings++;
                        w.write(line);
                        w.write("\n");
                    }
                } finally { r.close(); }
            }
            Map<String, Object> footer = new LinkedHashMap<String, Object>();
            footer.put("type", "footer");
            footer.put("events", events);
            footer.put("errors", errors);
            footer.put("warnings", warnings);
            w.write(Json.write(footer));
            w.write("\n");
        } finally { w.close(); }
        return new int[]{events, errors, warnings};
    }
}
