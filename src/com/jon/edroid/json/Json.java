package com.jon.edroid.json;

import java.io.*;
import java.util.*;

/** Minimal JSON: streaming reader for selective parsing of huge documents
 *  (the F-Droid index), a generic parser for small documents (GitHub API,
 *  sidecars), and a writer. No Android dependencies, so it is JVM-testable. */
public final class Json {
    private Json() {}

    public static final class Reader implements Closeable {
        private final java.io.Reader in;
        private int pushback = -2;
        public Reader(InputStream is) throws IOException { in = new BufferedReader(new InputStreamReader(is, "UTF-8"), 65536); }
        public Reader(String s) { in = new StringReader(s); }

        private int read() throws IOException {
            if (pushback != -2) { int c = pushback; pushback = -2; return c; }
            return in.read();
        }
        private void unread(int c) { pushback = c; }
        /** Next non-whitespace char, or -1 at EOF. Does not consume it. */
        public int peek() throws IOException {
            int c;
            do { c = read(); } while (c == ' ' || c == '\n' || c == '\r' || c == '\t');
            unread(c);
            return c;
        }
        /** Consumes and returns the next non-whitespace char. */
        public int next() throws IOException { peek(); return read(); }
        public boolean consume(char want) throws IOException {
            if (peek() == want) { read(); return true; }
            return false;
        }
        public void expect(char want) throws IOException {
            int c = peek(); read();
            if (c != want) throw new IOException("JSON: expected '" + want + "' got '" + (char) c + "'");
        }
        public String readString() throws IOException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                int c = read();
                if (c == -1) throw new IOException("JSON: unterminated string");
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    int e = read();
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': {
                            int v = 0;
                            for (int i = 0; i < 4; i++) v = v * 16 + Character.digit(read(), 16);
                            sb.append((char) v);
                            break;
                        }
                        default: throw new IOException("JSON: bad escape \\" + (char) e);
                    }
                } else sb.append((char) c);
            }
        }
        /** Reads a number/true/false/null literal as raw text. */
        public String readLiteral() throws IOException {
            StringBuilder sb = new StringBuilder();
            int c = peek();
            while (c != -1 && ",}] \n\r\t".indexOf(c) < 0) { sb.append((char) read()); c = read(); unread(c); }
            return sb.toString();
        }
        public long readLong() throws IOException {
            String s = readLiteral();
            try { return Long.parseLong(s); } catch (NumberFormatException e) { return (long) Double.parseDouble(s); }
        }
        public void skipValue() throws IOException {
            int c = peek();
            if (c == '{') {
                read();
                if (consume('}')) return;
                while (true) {
                    readString(); expect(':'); skipValue();
                    if (consume('}')) return;
                    expect(',');
                }
            } else if (c == '[') {
                read();
                if (consume(']')) return;
                while (true) {
                    skipValue();
                    if (consume(']')) return;
                    expect(',');
                }
            } else if (c == '"') readString();
            else readLiteral();
        }
        public void close() throws IOException { in.close(); }
    }

    /** Generic parse for small documents. Numbers -> Long/Double. */
    public static Object parse(String s) throws IOException { return parse(new Reader(s)); }
    public static Object parse(Reader r) throws IOException {
        int c = r.peek();
        if (c == '{') {
            r.read();
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            if (r.consume('}')) return m;
            while (true) {
                String k = r.readString(); r.expect(':');
                m.put(k, parse(r));
                if (r.consume('}')) return m;
                r.expect(',');
            }
        }
        if (c == '[') {
            r.read();
            List<Object> l = new ArrayList<Object>();
            if (r.consume(']')) return l;
            while (true) {
                l.add(parse(r));
                if (r.consume(']')) return l;
                r.expect(',');
            }
        }
        if (c == '"') return r.readString();
        String lit = r.readLiteral();
        if (lit.equals("true")) return Boolean.TRUE;
        if (lit.equals("false")) return Boolean.FALSE;
        if (lit.equals("null") || lit.isEmpty()) return null;
        try { return Long.valueOf(lit); } catch (NumberFormatException e) { return Double.valueOf(lit); }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Collections.<String, Object>emptyMap();
    }
    @SuppressWarnings("unchecked")
    public static List<Object> asList(Object o) {
        return o instanceof List ? (List<Object>) o : Collections.emptyList();
    }
    public static String asString(Object o) { return o == null ? "" : String.valueOf(o); }
    public static long asLong(Object o) { return o instanceof Number ? ((Number) o).longValue() : 0L; }

    public static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    public static String write(Object o) {
        StringBuilder sb = new StringBuilder();
        write(o, sb);
        return sb.toString();
    }
    private static void write(Object o, StringBuilder sb) {
        if (o == null) sb.append("null");
        else if (o instanceof String) sb.append(quote((String) o));
        else if (o instanceof Number || o instanceof Boolean) sb.append(o);
        else if (o instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(String.valueOf(e.getKey()))).append(':');
                write(e.getValue(), sb);
            }
            sb.append('}');
        } else if (o instanceof Iterable) {
            sb.append('[');
            boolean first = true;
            for (Object v : (Iterable<?>) o) {
                if (!first) sb.append(',');
                first = false;
                write(v, sb);
            }
            sb.append(']');
        } else sb.append(quote(String.valueOf(o)));
    }
}
