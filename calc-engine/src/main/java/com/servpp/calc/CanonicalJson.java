package com.servpp.calc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Canonical wire encoding for spp-calc/1 and spp-pool/1. */
public final class CanonicalJson {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private CanonicalJson() { }

    public static byte[] encode(Object value) {
        return encode(value, false);
    }

    /** Encodes bound business numbers directly as canonical decimal strings. */
    public static byte[] encodeBusinessNumbers(Object value) {
        return encode(value, true);
    }

    private static byte[] encode(Object value, boolean businessNumbers) {
        var json = new StringBuilder();
        append(json, value, businessNumbers);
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

    private static void append(StringBuilder json, Object value, boolean businessNumbers) {
        switch (value) {
            case null -> json.append("null");
            case Boolean flag -> json.append(flag);
            case Integer integer -> json.append(integer);
            case Long integer -> json.append(integer);
            case BigDecimal decimal when businessNumbers -> string(json, decimal(decimal));
            case String string -> string(json, string);
            case List<?> values -> {
                json.append('[');
                boolean comma = false;
                for (Object element : values) {
                    if (comma) json.append(',');
                    append(json, element, businessNumbers);
                    comma = true;
                }
                json.append(']');
            }
            case Map<?, ?> fields -> {
                var keys = new ArrayList<String>(fields.size());
                for (Object key : fields.keySet()) {
                    if (!(key instanceof String text)) throw new IllegalArgumentException("Expected a string JSON key");
                    keys.add(text);
                }
                keys.sort(CanonicalJson::compareKeys);
                json.append('{');
                boolean comma = false;
                for (String key : keys) {
                    if (comma) json.append(',');
                    string(json, key);
                    json.append(':');
                    append(json, fields.get(key), businessNumbers);
                    comma = true;
                }
                json.append('}');
            }
            default -> throw new IllegalArgumentException("Unsupported canonical JSON value: " + value.getClass());
        }
    }

    private static int compareKeys(String left, String right) {
        int end = Math.min(left.length(), right.length());
        for (int index = 0; index < end; index++) {
            char a = left.charAt(index);
            char b = right.charAt(index);
            if (a == b) continue;
            // UTF-16 and scalar order agree until a surrogate crosses the BMP boundary.
            if (Character.isHighSurrogate(a) || Character.isHighSurrogate(b)) {
                return Integer.compare(left.codePointAt(index), right.codePointAt(index));
            }
            return Character.compare(a, b);
        }
        return Integer.compare(left.length(), right.length());
    }

    private static void string(StringBuilder json, String value) {
        json.append('"');
        for (int index = 0; index < value.length(); index++) {
            char code = value.charAt(index);
            if (Character.isHighSurrogate(code)) {
                if (index + 1 == value.length() || !Character.isLowSurrogate(value.charAt(index + 1)))
                    throw new IllegalArgumentException("Isolated surrogate in JSON");
                json.append(code).append(value.charAt(++index));
            } else {
                if (Character.isLowSurrogate(code)) throw new IllegalArgumentException("Isolated surrogate in JSON");
                if (code == '"' || code == '\\') json.append('\\');
                if (code < 32) json.append("\\u00").append(HEX[code >> 4]).append(HEX[code & 15]);
                else json.append(code);
            }
        }
        json.append('"');
    }
}
