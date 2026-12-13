package com.servpp.lang.models.app.expr;

import com.servpp.calc.CalcTree;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Straight-line wire decoders of a binary push group (A-416). For each pushed service the compiler emits one method
 * that reads every projected input in its fixed order: a typed read at the running offset, the bounds and flag
 * checks of {@code PushEncoding.Binary}, and no per-field dispatch, field table or decode plan at run time. Strings
 * and decimals outside the word range go to the host's {@code PushWire} from a fixed place in the code.
 *
 * <p>Two forms per service: the lane form (int / long inputs as words with the {@code PushWire.INT/LONG} marks, the
 * host's lane entry) and the vector form (boxed values, {@code PushEncoding.Binary.decodeVector} with a word buffer).
 * Both accept and reject exactly what the Binary decoder does; the encoder and the wire bytes are unchanged.
 */
public final class PushWireJava {
    enum Kind { BOOLEAN, INTEGER, LONG, DECIMAL, STRING, ENUM }

    record Input(String path, Kind kind, boolean nullable, boolean key, int length, int precision, int scale,
                 List<String> members) {
        int width() {
            return switch (kind) {
                case BOOLEAN -> 1;
                case INTEGER, ENUM -> Integer.BYTES;
                case LONG -> Long.BYTES;
                case DECIMAL -> precision <= 18 ? Long.BYTES : precision <= 38 ? 2 * Long.BYTES
                        : Math.toIntExact((precision * 3322L / 1000 + 8) / 8);
                case STRING -> 0;
            };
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
        var out = new StringBuilder("\n// ---- A-416 compiled wire decoders (PushEncoding.Binary format) ----\n");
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
        if (dimensions instanceof Number number && number.intValue() != 0) return null;
        String path = field.get("path") instanceof String text ? text : null;
        String type = field.get("type") instanceof String text ? text : null;
        if (path == null || type == null) return null;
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
                scale, members);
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
        out.append("private static final java.lang.invoke.VarHandle PW_I = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(int[].class, java.nio.ByteOrder.BIG_ENDIAN);\n");
        out.append("private static final java.lang.invoke.VarHandle PW_J = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.BIG_ENDIAN);\n");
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
        out.append("final int n = p.length;\ntry {\n");
        for (int i = 0; i < inputs.size(); i++) field(out, k, i, inputs.get(i), lane);
        out.append("} catch (ArrayIndexOutOfBoundsException truncated) {\n").append(BAD).append("\n}\n");
        out.append("if (at != n) ").append(BAD).append('\n');
        if (!lane) out.append("return v;\n");
        out.append("}\n");
    }

    private static void field(StringBuilder out, int k, int i, Input input, boolean lane) {
        out.append("{ // ").append(i).append(' ').append(input.path()).append(' ').append(input.layout()).append('\n');
        if (input.nullable()) out.append("final int f = p[at++];\nif ((f & ~1) != 0) ").append(BAD).append('\n');
        if (input.kind() == Kind.STRING) {
            out.append("final int s = (int) PW_I.get(p, at);\nat += 4;\n");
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

    private static void zero(StringBuilder out, int width) {
        switch (width) {
            case 1 -> out.append("if (p[at] != 0) ");
            case 4 -> out.append("if ((int) PW_I.get(p, at) != 0) ");
            case 8 -> out.append("if ((long) PW_J.get(p, at) != 0L) ");
            case 16 -> out.append("if ((long) PW_J.get(p, at) != 0L || (long) PW_J.get(p, at + 8) != 0L) ");
            default -> out.append("for (int z = at; z < at + ").append(width).append("; z++) if (p[z] != 0) ");
        }
        out.append(BAD).append('\n');
    }

    private static void present(StringBuilder out, int k, int i, Input input, boolean lane) {
        String value = "v[" + i + "]";
        switch (input.kind()) {
            case BOOLEAN -> out.append("final int b = p[at];\nif ((b & ~1) != 0) ").append(BAD).append('\n')
                    .append(value).append(" = b != 0 ? Boolean.TRUE : Boolean.FALSE;\n");
            case INTEGER -> {
                if (lane) out.append("w[").append(2 * i).append("] = (int) PW_I.get(p, at);\n")
                        .append(value).append(" = com.servpp.hosted.spi.PushWire.INT;\n");
                else out.append(value).append(" = Integer.valueOf((int) PW_I.get(p, at));\n");
            }
            case LONG -> {
                if (lane) out.append("w[").append(2 * i).append("] = (long) PW_J.get(p, at);\n")
                        .append(value).append(" = com.servpp.hosted.spi.PushWire.LONG;\n");
                else out.append(value).append(" = Long.valueOf((long) PW_J.get(p, at));\n");
            }
            case ENUM -> out.append("final int o = (int) PW_I.get(p, at);\nif (o < 0 || o >= ")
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
                    out.append("final long lo = (long) PW_J.get(p, at);\n")
                            .append("if (lo > -").append(bound).append(" && lo < ").append(bound).append(") {\n");
                } else {
                    out.append("final long hi = (long) PW_J.get(p, at), lo = (long) PW_J.get(p, at + 8);\n")
                            .append("if (hi == lo >> 63 && lo > -").append(bound).append(" && lo < ").append(bound).append(") {\n");
                }
                out.append("w[").append(2 * i).append("] = lo;\nw[").append(2 * i + 1).append("] = lo >> 63;\n")
                        .append(value).append(" = com.servpp.hosted.spi.PushEncoding.WORD;\n} else ").append(wide);
            }
            case STRING -> throw new IllegalStateException();
        }
    }
}
