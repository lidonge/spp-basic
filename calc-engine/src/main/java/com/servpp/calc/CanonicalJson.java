package com.servpp.calc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Canonical wire encoding for spp-calc/1 and spp-pool/1. */
public final class CanonicalJson {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private CanonicalJson() { }

    public static byte[] encode(Object value) {
        var json = new StringBuilder();
        append(json, value);
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static String decimal(BigDecimal value) {
        return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
    }

    private static void append(StringBuilder json, Object value) {
        switch (value) {
            case null -> json.append("null");
            case Boolean flag -> json.append(flag);
            case Integer integer -> json.append(integer);
            case Long integer -> json.append(integer);
            case String string -> string(json, string);
            case List<?> values -> {
                json.append('[');
                boolean comma = false;
                for (Object element : values) {
                    if (comma) json.append(',');
                    append(json, element);
                    comma = true;
                }
                json.append(']');
            }
            case Map<?, ?> fields -> {
                var keys = new ArrayList<String>();
                for (Object key : fields.keySet()) {
                    if (!(key instanceof String text)) throw new IllegalArgumentException("Expected a string JSON key");
                    keys.add(text);
                }
                keys.sort((a, b) -> Arrays.compare(a.codePoints().toArray(), b.codePoints().toArray()));
                json.append('{');
                boolean comma = false;
                for (String key : keys) {
                    if (comma) json.append(',');
                    string(json, key);
                    json.append(':');
                    append(json, fields.get(key));
                    comma = true;
                }
                json.append('}');
            }
            default -> throw new IllegalArgumentException("Unsupported canonical JSON value: " + value.getClass());
        }
    }

    private static void string(StringBuilder json, String value) {
        json.append('"');
        value.codePoints().forEach(code -> {
            if (code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE)
                throw new IllegalArgumentException("Isolated surrogate in JSON");
            if (code == '"' || code == '\\') json.append('\\');
            if (code < 32) json.append("\\u00").append(HEX[code >> 4]).append(HEX[code & 15]);
            else json.appendCodePoint(code);
        });
        json.append('"');
    }
}
