package clipoc;

import java.util.Base64;

/** Just enough JSON writing for flat responses; no dependency to shade. */
final class Json {
    private Json() {
    }

    static String str(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
            }
        }
        return b.append('"').toString();
    }

    static String b64(byte[] v) {
        return v == null ? "null" : "\"" + Base64.getEncoder().encodeToString(v) + "\"";
    }

    /** Builds one flat object: alternating key, already-encoded JSON value. */
    static String obj(String... kv) {
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (i > 0) b.append(',');
            b.append(str(kv[i])).append(':').append(kv[i + 1]);
        }
        return b.append('}').toString();
    }
}
