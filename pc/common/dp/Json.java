package dp;

import java.util.*;

/** Small strict JSON reader/writer: objects are Maps, arrays are Lists. */
public final class Json {
    private final String s;
    private int i, depth;

    private Json(String s) { this.s = s; }

    public static Object parse(String text) {
        Json p = new Json(text);
        Object v = p.value();
        p.space();
        if (p.i != p.s.length()) throw new IllegalArgumentException("JSON: trailing data");
        return v;
    }

    private void space() { while (i < s.length() && s.charAt(i) <= ' ') i++; }

    private char peek() {
        space();
        if (i >= s.length()) throw new IllegalArgumentException("JSON: unexpected end");
        return s.charAt(i);
    }

    private void expect(char c) {
        if (peek() != c) throw new IllegalArgumentException("JSON: expected " + c);
        i++;
    }

    private Object value() {
        char c = peek();
        if (c == '"') return string();
        if (c == '{') {
            if (++depth > 64) throw new IllegalArgumentException("JSON: too deep");
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            if (peek() != '}') {
                while (true) {
                    if (peek() != '"') throw new IllegalArgumentException("JSON: bad key");
                    String k = string();
                    expect(':');
                    m.put(k, value());
                    if (peek() != ',') break;
                    i++;
                }
            }
            expect('}');
            depth--;
            return m;
        }
        if (c == '[') {
            if (++depth > 64) throw new IllegalArgumentException("JSON: too deep");
            i++;
            List<Object> l = new ArrayList<>();
            if (peek() != ']') {
                while (true) {
                    l.add(value());
                    if (peek() != ',') break;
                    i++;
                }
            }
            expect(']');
            depth--;
            return l;
        }
        if (s.startsWith("true", i)) { i += 4; return true; }
        if (s.startsWith("false", i)) { i += 5; return false; }
        if (s.startsWith("null", i)) { i += 4; return null; }
        int start = i;
        while (i < s.length() && "+-.eE0123456789".indexOf(s.charAt(i)) >= 0) i++;
        String n = s.substring(start, i);
        if (n.indexOf('.') < 0 && n.indexOf('e') < 0 && n.indexOf('E') < 0) return Long.parseLong(n);
        return Double.parseDouble(n);
    }

    private String string() {
        StringBuilder b = new StringBuilder();
        i++;
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            char e = s.charAt(i++);
            switch (e) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                default: b.append(e);
            }
        }
    }

    public static String write(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v);
        return b.toString();
    }

    private static void write(StringBuilder b, Object v) {
        if (v == null) b.append("null");
        else if (v instanceof String) quote(b, (String) v);
        else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) b.append(',');
                first = false;
                quote(b, (String) e.getKey());
                b.append(':');
                write(b, e.getValue());
            }
            b.append('}');
        }
        else if (v instanceof Collection) {
            b.append('[');
            boolean first = true;
            for (Object o : (Collection<?>) v) {
                if (!first) b.append(',');
                first = false;
                write(b, o);
            }
            b.append(']');
        }
        else b.append(v);
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 32) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }

    /** Build an object from key, value, key, value... */
    public static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o) {
        return o instanceof List ? (List<Object>) o : new ArrayList<>();
    }

    public static String str(Object o, String def) {
        return o instanceof String ? (String) o : def;
    }
}
