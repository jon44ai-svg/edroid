package com.jon.edroid.store;

import com.jon.edroid.json.Json;
import java.util.*;

/** R24: pure model behind the structured log viewer. Parses
 *  edroid.log/1 JSONL (header + events + footer) into human events so
 *  the UI never has to dump raw JSON into a dialog. JVM-testable. */
public final class LogViewer {
    private LogViewer() {}

    public static final class Event {
        public String ts = "", session = "", level = "info", cat = "", msg = "";
        public long seq = 0;
        public Map<String, Object> data;
        public String raw = "";
        public String key() { return session + ":" + seq + ":" + ts; }
        public boolean isError() {
            return "error".equals(level) || "warn".equals(level)
                    || "warning".equals(level);
        }
        public boolean isBuild() {
            return cat != null && (cat.startsWith("build")
                    || cat.equals("termux") || cat.equals("patches")
                    || cat.equals("zips"));
        }
        /** "2026-12-22 00:07:11" from ISO ts; raw ts if unparseable. */
        public String humanTime() {
            if (ts != null && ts.length() >= 19 && ts.charAt(10) == 'T')
                return ts.substring(0, 10) + " " + ts.substring(11, 19);
            return ts == null ? "" : ts;
        }
        public String clockTime() {
            String h = humanTime();
            return h.length() >= 19 ? h.substring(11, 19) : h;
        }
        /** Pretty key: value lines for the expandable data section. */
        public String prettyData() {
            if (data == null || data.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Object> e : data.entrySet()) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(e.getKey()).append(": ")
                  .append(prettyValue(e.getValue(), 0));
            }
            return sb.toString();
        }
        public String copyText() {
            StringBuilder sb = new StringBuilder();
            sb.append(humanTime()).append(" [").append(level).append("] [")
              .append(cat).append("] ").append(msg);
            String d = prettyData();
            if (!d.isEmpty()) sb.append("\n").append(d);
            return sb.toString();
        }
        boolean matches(String filter, String query) {
            if ("errors".equals(filter) && !isError()) return false;
            if ("builds".equals(filter) && !isBuild()) return false;
            if (query != null && !query.trim().isEmpty()) {
                String q = query.trim().toLowerCase(Locale.US);
                String hay = (msg + " " + cat + " " + level + " " + ts
                        + " " + prettyData()).toLowerCase(Locale.US);
                if (!hay.contains(q)) return false;
            }
            return true;
        }
    }

    static String prettyValue(Object v, int depth) {
        if (v == null) return "—";
        if (v instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) v;
            if (m.isEmpty()) return "{}";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                sb.append("\n");
                for (int i = 0; i <= depth; i++) sb.append("  ");
                sb.append(e.getKey()).append(": ")
                  .append(prettyValue(e.getValue(), depth + 1));
            }
            return sb.toString();
        }
        if (v instanceof List) {
            List<?> l = (List<?>) v;
            StringBuilder sb = new StringBuilder();
            for (Object o : l) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(prettyValue(o, depth));
            }
            return sb.toString();
        }
        return String.valueOf(v);
    }

    public static final class Parsed {
        public final List<Event> events = new ArrayList<Event>();
        public Map<String, Object> header;
        public boolean looksLikeEdroidLog = false;
        public int errors = 0;
    }

    /** Parse JSONL text; non-JSON lines are skipped (counted nowhere),
     *  header/footer recognised, events kept in file order. */
    public static Parsed parse(String text) {
        Parsed p = new Parsed();
        if (text == null) return p;
        for (String line : text.split("\n", -1)) {
            String s = line.trim();
            if (!s.startsWith("{")) continue;
            Object o;
            try { o = Json.parse(s); } catch (Exception e) { continue; }
            Map<String, Object> m = Json.asMap(o);
            if (m == null) continue;
            String type = Json.asString(m.get("type"));
            if ("header".equals(type)) {
                p.header = m;
                if (Json.asString(m.get("schema")).startsWith("edroid.log"))
                    p.looksLikeEdroidLog = true;
                continue;
            }
            if ("footer".equals(type)) { p.looksLikeEdroidLog = true; continue; }
            if (!"event".equals(type) && !m.containsKey("msg")) continue;
            Event e = new Event();
            e.ts = Json.asString(m.get("ts"));
            e.session = Json.asString(m.get("session"));
            e.level = Json.asString(m.get("level"));
            if (e.level.isEmpty()) e.level = "info";
            e.cat = Json.asString(m.get("cat"));
            e.msg = Json.asString(m.get("msg"));
            Object seq = m.get("seq");
            if (seq instanceof Number) e.seq = ((Number) seq).longValue();
            e.data = Json.asMap(m.get("data"));
            e.raw = s;
            p.events.add(e);
            if (e.isError()) p.errors++;
            p.looksLikeEdroidLog = true;
        }
        return p;
    }

    /** filter: all|errors|builds. Newest first for display. */
    public static List<Event> filter(List<Event> events, String filter,
                                     String query) {
        List<Event> out = new ArrayList<Event>();
        for (int i = events.size() - 1; i >= 0; i--) {
            Event e = events.get(i);
            if (e.matches(filter, query)) out.add(e);
        }
        return out;
    }

    /** Human one-line summary of an export header, or "" if none. */
    public static String headerSummary(Map<String, Object> header) {
        if (header == null) return "";
        Map<String, Object> app = Json.asMap(header.get("app"));
        Map<String, Object> dev = Json.asMap(header.get("device"));
        StringBuilder sb = new StringBuilder();
        if (app != null) sb.append(Json.asString(app.get("name")))
                .append(" v").append(Json.asString(app.get("version")));
        if (dev != null) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(Json.asString(dev.get("manufacturer"))).append(" ")
              .append(Json.asString(dev.get("model")))
              .append(", Android ").append(Json.asString(dev.get("android")));
        }
        String at = Json.asString(header.get("exported_at"));
        if (at.length() >= 19) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("Exported ").append(at.substring(0, 10)).append(" ")
              .append(at.substring(11, 19));
        }
        return sb.toString();
    }
}
