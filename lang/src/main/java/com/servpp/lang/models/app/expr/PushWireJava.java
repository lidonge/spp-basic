package com.servpp.lang.models.app.expr;

import com.servpp.calc.CalcTree;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Straight-line wire decoders of a binary push group. For each pushed service the compiler emits one method
 * that reads every projected input in its fixed order: a typed read at the running offset, the bounds and flag
 * checks of {@code PushEncoding.Binary}, and no per-field dispatch, field table or decode plan at run time. Strings
 * and decimals outside the word range go to the host's {@code PushWire} from a fixed place in the code.
 *
 * <p>Two forms per service: the lane form (int / long inputs as words with the {@code PushWire.INT/LONG} marks, the
 * host's lane entry) and the vector form (boxed values, {@code PushEncoding.Binary.decodeVector} with a word buffer).
 * Both accept and reject exactly what the Binary decoder does; the encoder and the wire bytes are unchanged.
 *
 * <p>An array of per-call values (kind {@code ARRAY}) decodes in both forms to {@code Object[][]} in v[i]: its flag
 * and count, then every element's fields read straight into a boxed row, element strings through the static
 * {@code PushWire.elementText} (no host cache), no words.
 */
public final class PushWireJava {
    enum Kind { BOOLEAN, INTEGER, LONG, DECIMAL, STRING, ENUM, ARRAY }

    private static final java.util.regex.Pattern IDENTIFIER = java.util.regex.Pattern.compile("[a-zA-Z_$][a-zA-Z0-9_$]*");

    record Input(String path, Kind kind, boolean nullable, boolean key, int length, int precision, int scale,
                 List<String> members, List<Input> elements) {
        int width() {
            return switch (kind) {
                case BOOLEAN -> 1;
                case INTEGER, ENUM -> Integer.BYTES;
                case LONG -> Long.BYTES;
                case DECIMAL -> precision <= 18 ? Long.BYTES : precision <= 38 ? 2 * Long.BYTES
                        : Math.toIntExact((precision * 3322L / 1000 + 8) / 8);
                case STRING, ARRAY -> 0;
            };
        }

        /** The fewest bytes one element of an array takes (PushEncoding.Field.elementMinimum). */
        int elementMinimum() {
            int size = 0;
            for (var element : elements)
                size += (element.nullable() ? 1 : 0) + (element.kind() == Kind.STRING ? Integer.BYTES : element.width());
            return size;
        }

        /** The host compares this with the deployed manifest when it loads the group (same rule in HostedPushProjection). */
        String layout() {
            String text = switch (kind) {
                case BOOLEAN -> "Z";
                case INTEGER -> "I";
                case LONG -> "J";
                case DECIMAL -> "D" + precision + "." + scale;
                case STRING -> "S" + length + (key ? "K" : "");
                case ENUM -> "E[" + String.join("|", members) + "]";
                case ARRAY -> "A[" + String.join(",", elements.stream().map(Input::layout).toList()) + "]";
            };
            return nullable ? text + "?" : text;
        }
    }

    private PushWireJava() { }

    /**
     * The unit members (HostedPushUnit wire methods) for a group projection {encoding, services}; empty when the group
     * is not binary or has an input the host does not decode with the Binary codec.
     */
    public static String unitMembers(Map<String, Object> group) {
        var services = services(group);
        if (services == null) return "";
        var out = new StringBuilder("\n// ---- compiled wire decoders (PushEncoding.Binary format) ----\n");
        out.append("@Override public boolean wireDecoders() { return true; }\n");
        dispatch(out, services, "@Override public ");
        body(out, services);
        return out.toString();
    }

    /** A standalone class with the same decoders (static methods), compiled against calc-engine only; for tests. */
    public static String standalone(String packageName, String className, Map<String, Object> group) {
        var services = services(group);
        if (services == null) return null;
        var out = new StringBuilder();
        out.append("package ").append(packageName).append(";\n\n");
        out.append("public final class ").append(className).append(" {\n");
        dispatch(out, services, "public static ");
        body(out, services);
        out.append("}\n");
        return out.toString();
    }

    private record Service(String name, List<Input> inputs) { }

    private static List<Service> services(Map<String, Object> group) {
        if (!"binary".equals(group.get("encoding"))) return null;
        var result = new ArrayList<Service>();
        for (var entry : CalcTree.map(group, "services").entrySet()) {
            var inputs = new ArrayList<Input>();
            for (Object raw : CalcTree.list(CalcTree.map(entry.getValue()), "inputs")) {
                var input = input(CalcTree.map(raw));
                if (input == null) return null;
                inputs.add(input);
            }
            result.add(new Service(entry.getKey(), inputs));
        }
        return result;
    }

    /** Mirrors HostedPushProjection.input; null for anything it would reject. */
    @SuppressWarnings("unchecked")
    private static Input input(Map<String, Object> field) {
        Object dimensions = field.get("dimensions");
        boolean array = dimensions instanceof Number number && number.intValue() == 1;
        if (dimensions instanceof Number number && number.intValue() != 0 && !array) return null;
        if (array != field.containsKey("elements")) return null;
        String path = field.get("path") instanceof String text ? text : null;
        String type = field.get("type") instanceof String text ? text : null;
        if (path == null || type == null) return null;
        if (array) return array(field, path, type);
        Kind kind = field.containsKey("members") ? Kind.ENUM : switch (type) {
            case "boolean" -> Kind.BOOLEAN;
            case "short", "int" -> Kind.INTEGER;
            case "long" -> Kind.LONG;
            case "BigDecimal", "java.math.BigDecimal", "decimal" -> Kind.DECIMAL;
            case "String" -> Kind.STRING;
            default -> null;
        };
        if (kind == null) return null;
        int length = 0, precision = 0, scale = 0;
        if (kind == Kind.STRING) {
            length = field.containsKey("length") ? ((Number) field.get("length")).intValue() : 255;
            if (length <= 0) return null;
        }
        if (kind == Kind.DECIMAL) {
            if (!(field.get("precision") instanceof Number p) || !(field.get("scale") instanceof Number s)) return null;
            precision = p.intValue();
            scale = s.intValue();
            if (precision <= 0 || scale < 0 || scale > precision) return null;
        }
        List<String> members = kind == Kind.ENUM ? List.copyOf((List<String>) field.get("members")) : List.of();
        if (kind == Kind.ENUM && members.isEmpty()) return null;
        Object nullable = field.get("nullable");
        if (nullable != null && !(nullable instanceof Boolean)) return null;
        return new Input(path, kind, Boolean.TRUE.equals(nullable), field.containsKey("keyOf"), length, precision,
                scale, members, List.of());
    }

    /** An array input: no key, a non-empty element schema of scalar entries with plain names in strictly rising order. */
    @SuppressWarnings("unchecked")
    private static Input array(Map<String, Object> field, String path, String type) {
        if (field.containsKey("keyOf") || field.containsKey("keyOwner") || !IDENTIFIER.matcher(type).matches()) return null;
        if (!(field.get("elements") instanceof List<?> entries) || entries.isEmpty()) return null;
        var elements = new ArrayList<Input>();
        String previous = null;
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> raw)) return null;
            var element = (Map<String, Object>) raw;
            if (element.containsKey("elements") || element.containsKey("keyOf") || element.containsKey("keyOwner"))
                return null;
            var parsed = input(element);
            if (parsed == null || parsed.kind() == Kind.ARRAY || !IDENTIFIER.matcher(parsed.path()).matches()) return null;
            if (previous != null && previous.compareTo(parsed.path()) >= 0) return null;
            previous = parsed.path();
            elements.add(parsed);
        }
        Object nullable = field.get("nullable");
        if (nullable != null && !(nullable instanceof Boolean)) return null;
        return new Input(path, Kind.ARRAY, Boolean.TRUE.equals(nullable), false, 0, 0, 0, List.of(), List.copyOf(elements));
    }

    private static void dispatch(StringBuilder out, List<Service> services, String modifiers) {
        out.append(modifiers).append("int wireIndex(String service) {\nswitch (service) {\n");
        for (int k = 0; k < services.size(); k++)
            out.append("case ").append(HostedPushJava.quote(services.get(k).name())).append(": return ").append(k).append(";\n");
        out.append("default: return -1;\n}\n}\n");
        out.append(modifiers).append("String wireLayout(int service) {\nswitch (service) {\n");
        for (int k = 0; k < services.size(); k++) {
            var layout = new StringBuilder();
            for (var input : services.get(k).inputs()) layout.append(layout.isEmpty() ? "" : ",").append(input.layout());
            out.append("case ").append(k).append(": return ").append(HostedPushJava.quote(layout.toString())).append(";\n");
        }
        out.append("default: return null;\n}\n}\n");
        out.append(modifiers).append("void decodeLane(int service, byte[] p, int at, Object[] v, long[] w, com.servpp.hosted.spi.PushWire x) {\nswitch (service) {\n");
        for (int k = 0; k < services.size(); k++)
            out.append("case ").append(k).append(": pw_lane").append(k).append("(p, at, v, w, x); return;\n");
        out.append("default: throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");\n}\n}\n");
        out.append(modifiers).append("Object[] decodeVector(int service, byte[] p, int at, long[] w, com.servpp.hosted.spi.PushWire x) {\nswitch (service) {\n");
        for (int k = 0; k < services.size(); k++)
            out.append("case ").append(k).append(": return pw_vector").append(k).append("(p, at, w, x);\n");
        out.append("default: throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");\n}\n}\n");
    }

    private static void body(StringBuilder out, List<Service> services) {
        for (int k = 0; k < services.size(); k++) {
            var inputs = services.get(k).inputs();
            for (int i = 0; i < inputs.size(); i++) {
                var input = inputs.get(i);
                if (input.kind() == Kind.ENUM) {
                    out.append("private static final String[] PW_E").append(k).append('_').append(i).append(" = {");
                    for (int m = 0; m < input.members().size(); m++)
                        out.append(m == 0 ? "" : ", ").append(HostedPushJava.quote(input.members().get(m)));
                    out.append("};\n");
                }
                if (input.kind() == Kind.DECIMAL)
                    out.append("private static final com.servpp.hosted.spi.PushDecimal PW_D").append(k).append('_').append(i)
                            .append(" = new com.servpp.hosted.spi.PushDecimal(").append(input.precision()).append(", ")
                            .append(input.scale()).append(");\n");
                for (int j = 0; j < input.elements().size(); j++) {
                    var element = input.elements().get(j);
                    String suffix = k + "_" + i + "_" + j;
                    if (element.kind() == Kind.ENUM) {
                        out.append("private static final String[] PW_E").append(suffix).append(" = {");
                        for (int m = 0; m < element.members().size(); m++)
                            out.append(m == 0 ? "" : ", ").append(HostedPushJava.quote(element.members().get(m)));
                        out.append("};\n");
                    }
                    if (element.kind() == Kind.DECIMAL)
                        out.append("private static final com.servpp.hosted.spi.PushDecimal PW_D").append(suffix)
                                .append(" = new com.servpp.hosted.spi.PushDecimal(").append(element.precision()).append(", ")
                                .append(element.scale()).append(");\n");
                }
            }
            method(out, k, services.get(k), true);
            method(out, k, services.get(k), false);
        }
    }

    private static final String BAD = "throw com.servpp.hosted.spi.PushWire.invalid();";

    private static void method(StringBuilder out, int k, Service service, boolean lane) {
        var inputs = service.inputs();
        out.append("/** ").append(service.name()).append(lane ? ", lane form. */\n" : ", vector form. */\n");
        if (lane) out.append("private static void pw_lane").append(k).append("(byte[] p, int at, Object[] v, long[] w, com.servpp.hosted.spi.PushWire x) {\n");
        else out.append("private static Object[] pw_vector").append(k).append("(byte[] p, int at, long[] w, com.servpp.hosted.spi.PushWire x) {\n")
                .append("final Object[] v = new Object[").append(inputs.size()).append("];\n");
        out.append("final int n = p.length;\n");
        for (int i = 0; i < inputs.size(); i++) field(out, k, i, inputs.get(i), lane);
        out.append("if (at != n) ").append(BAD).append('\n');
        if (!lane) out.append("return v;\n");
        out.append("}\n");
    }

    private static void field(StringBuilder out, int k, int i, Input input, boolean lane) {
        out.append("{ // ").append(i).append(' ').append(input.path()).append(' ').append(input.layout()).append('\n');
        // Explicit bounds before every read (the interpreted decoder's truncation catch, without a catch).
        if (input.nullable()) out.append("if (at >= n) ").append(BAD).append("\nfinal int f = p[at++];\nif ((f & ~1) != 0) ").append(BAD).append('\n');
        if (input.kind() == Kind.ARRAY) {
            array(out, k, i, input, lane);
            return;
        }
        if (input.kind() == Kind.STRING) {
            out.append("if (at + 4 > n) ").append(BAD).append("\nfinal int s = com.servpp.hosted.spi.PushWire.i32(p, at);\nat += 4;\n");
            out.append("if (s < 0 || s > n - at) ").append(BAD).append('\n');
            String call = (input.key() ? "x.key(" : "x.text(") + i + ", p, at, s, " + input.length() + ")";
            if (input.nullable()) {
                out.append("if (f == 0) {\nif (s != 0) ").append(BAD).append("\nv[").append(i).append("] = null;\n");
                if (input.key()) out.append("x.absentKey(").append(i).append(");\n");
                out.append("} else v[").append(i).append("] = ").append(call).append(";\n");
            } else {
                out.append("v[").append(i).append("] = ").append(call).append(";\n");
            }
            out.append("at += s;\n}\n");
            return;
        }
        int width = input.width();
        out.append("if (at + ").append(width).append(" > n) ").append(BAD).append('\n');
        if (input.nullable()) {
            out.append("if (f == 0) {\n");
            zero(out, width);
            out.append("v[").append(i).append("] = null;\n} else {\n");
            present(out, k, i, input, lane);
            out.append("}\n");
        } else {
            present(out, k, i, input, lane);
        }
        out.append("at += ").append(width).append(";\n}\n");
    }

    /** Count, then each element's fields into a boxed row; the same checks as the Binary decoder, in the same order. */
    private static void array(StringBuilder out, int k, int i, Input input, boolean lane) {
        out.append("if (at + 4 > n) ").append(BAD).append("\nfinal int c = com.servpp.hosted.spi.PushWire.i32(p, at);\nat += 4;\n");
        if (input.nullable()) out.append("if (f == 0) {\nif (c != 0) ").append(BAD).append("\nv[").append(i).append("] = null;\n} else {\n");
        out.append("if (c < 0 || c > (n - at) / ").append(input.elementMinimum()).append(") ").append(BAD).append('\n');
        out.append("final Object[][] a = new Object[c][];\nfor (int e = 0; e < c; e++) {\n")
                .append("final Object[] r = new Object[").append(input.elements().size()).append("];\n");
        for (int j = 0; j < input.elements().size(); j++) element(out, k + "_" + i + "_" + j, j, input.elements().get(j), lane);
        out.append("a[e] = r;\n}\nv[").append(i).append("] = a;\n");
        if (input.nullable()) out.append("}\n");
        out.append("}\n");
    }

    /**
     * One element field into r[j]: boxed values only (no words, no marks), strings without a host cache. A decimal is
     * read exactly as the Binary decoder reads it in both forms (outside its declared range it throws the decoder's
     * ArithmeticException; the lane host answers any exception on its ordinary path).
     */
    private static void element(StringBuilder out, String suffix, int j, Input input, boolean lane) {
        out.append("{ // element ").append(j).append(' ').append(input.path()).append(' ').append(input.layout()).append('\n');
        if (input.nullable()) out.append("if (at >= n) ").append(BAD).append("\nfinal int ef = p[at++];\nif ((ef & ~1) != 0) ").append(BAD).append('\n');
        String value = "r[" + j + "]";
        if (input.kind() == Kind.STRING) {
            out.append("if (at + 4 > n) ").append(BAD).append("\nfinal int es = com.servpp.hosted.spi.PushWire.i32(p, at);\nat += 4;\n");
            out.append("if (es < 0 || es > n - at) ").append(BAD).append('\n');
            String call = "com.servpp.hosted.spi.PushWire.elementText(p, at, es, " + input.length() + ")";
            if (input.nullable()) out.append("if (ef == 0) {\nif (es != 0) ").append(BAD).append("\n} else ")
                    .append(value).append(" = ").append(call).append(";\n");
            else out.append(value).append(" = ").append(call).append(";\n");
            out.append("at += es;\n}\n");
            return;
        }
        int width = input.width();
        out.append("if (at + ").append(width).append(" > n) ").append(BAD).append('\n');
        if (input.nullable()) {
            out.append("if (ef == 0) {\n");
            zero(out, width);
            out.append("} else {\n");
        }
        switch (input.kind()) {
            case BOOLEAN -> out.append("final int eb = p[at];\nif ((eb & ~1) != 0) ").append(BAD).append('\n')
                    .append(value).append(" = Boolean.valueOf(eb != 0);\n");
            case INTEGER -> out.append(value).append(" = Integer.valueOf(com.servpp.hosted.spi.PushWire.i32(p, at));\n");
            case LONG -> out.append(value).append(" = Long.valueOf(com.servpp.hosted.spi.PushWire.i64(p, at));\n");
            case ENUM -> out.append("final int eo = com.servpp.hosted.spi.PushWire.i32(p, at);\nif (eo < 0 || eo >= ")
                    .append(input.members().size()).append(") ").append(BAD).append('\n')
                    .append(value).append(" = PW_E").append(suffix).append("[eo];\n");
            case DECIMAL -> out.append(value).append(" = PW_D").append(suffix).append(".read(p, at);\n");
            case STRING, ARRAY -> throw new IllegalStateException();
        }
        if (input.nullable()) out.append("}\n");
        out.append("at += ").append(width).append(";\n}\n");
    }

    private static void zero(StringBuilder out, int width) {
        switch (width) {
            case 1 -> out.append("if (p[at] != 0) ");
            case 4 -> out.append("if (com.servpp.hosted.spi.PushWire.i32(p, at) != 0) ");
            case 8 -> out.append("if (com.servpp.hosted.spi.PushWire.i64(p, at) != 0L) ");
            case 16 -> out.append("if (com.servpp.hosted.spi.PushWire.i64(p, at) != 0L || com.servpp.hosted.spi.PushWire.i64(p, at + 8) != 0L) ");
            default -> out.append("for (int z = at; z < at + ").append(width).append("; z++) if (p[z] != 0) ");
        }
        out.append(BAD).append('\n');
    }

    private static void present(StringBuilder out, int k, int i, Input input, boolean lane) {
        String value = "v[" + i + "]";
        switch (input.kind()) {
            case BOOLEAN -> out.append("final int b = p[at];\nif ((b & ~1) != 0) ").append(BAD).append('\n')
                    .append(value).append(" = Boolean.valueOf(b != 0);\n");
            case INTEGER -> {
                if (lane) out.append("w[").append(2 * i).append("] = com.servpp.hosted.spi.PushWire.i32(p, at);\n")
                        .append(value).append(" = com.servpp.hosted.spi.PushWire.INT;\n");
                else out.append(value).append(" = Integer.valueOf(com.servpp.hosted.spi.PushWire.i32(p, at));\n");
            }
            case LONG -> {
                if (lane) out.append("w[").append(2 * i).append("] = com.servpp.hosted.spi.PushWire.i64(p, at);\n")
                        .append(value).append(" = com.servpp.hosted.spi.PushWire.LONG;\n");
                else out.append(value).append(" = Long.valueOf(com.servpp.hosted.spi.PushWire.i64(p, at));\n");
            }
            case ENUM -> out.append("final int o = com.servpp.hosted.spi.PushWire.i32(p, at);\nif (o < 0 || o >= ")
                    .append(input.members().size()).append(") ").append(BAD).append('\n')
                    .append(value).append(" = PW_E").append(k).append('_').append(i).append("[o];\n");
            case DECIMAL -> {
                String wide = value + " = x.decimal(" + i + ", p, at, PW_D" + k + "_" + i + ");\n";
                int precision = input.precision();
                if (precision > 38) {
                    out.append(wide);
                    return;
                }
                String bound = "1" + "0".repeat(Math.min(precision, 18)) + "L";
                if (precision <= 18) {
                    out.append("final long lo = com.servpp.hosted.spi.PushWire.i64(p, at);\n")
                            .append("if (lo > -").append(bound).append(" && lo < ").append(bound).append(") {\n");
                } else {
                    out.append("final long hi = com.servpp.hosted.spi.PushWire.i64(p, at), lo = com.servpp.hosted.spi.PushWire.i64(p, at + 8);\n")
                            .append("if (hi == lo >> 63 && lo > -").append(bound).append(" && lo < ").append(bound).append(") {\n");
                }
                out.append("w[").append(2 * i).append("] = lo;\nw[").append(2 * i + 1).append("] = lo >> 63;\n")
                        .append(value).append(" = com.servpp.hosted.spi.PushWire.WORD;\n} else ").append(wide);
            }
            case STRING, ARRAY -> throw new IllegalStateException();
        }
    }
}
