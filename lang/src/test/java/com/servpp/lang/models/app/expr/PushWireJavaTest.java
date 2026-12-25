package com.servpp.lang.models.app.expr;

import com.servpp.hosted.spi.PushDecimal;
import com.servpp.hosted.spi.PushEncoding;
import com.servpp.hosted.spi.PushEncoding.Field;
import com.servpp.hosted.spi.PushEncoding.Kind;
import com.servpp.hosted.spi.PushWire;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.tools.ToolProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.Assert.*;

/**
 * the generated straight-line decoders of every field kind against PushEncoding.Binary (the interpreted
 * decoder and the unchanged encoder). Random values and corruptions at random offsets; the vector form must give the
 * Binary decoder's outcome and values exactly, the lane form the same values in lane form wherever the lane accepts
 * (and must accept every plain payload), and accepted payloads re-encode to the same bytes.
 */
public class PushWireJavaTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Map<String, Object> input(String path, String type, Object... extra) {
        var input = new LinkedHashMap<String, Object>();
        input.put("path", path);
        input.put("type", type);
        input.put("dimensions", 0);
        for (int i = 0; i < extra.length; i += 2) input.put((String) extra[i], extra[i + 1]);
        return input;
    }

    private static List<Map<String, Object>> everyKind() {
        return List.of(
                input("a.flag", "boolean", "nullable", false),
                input("a.maybe", "boolean", "nullable", true),
                input("b.count", "int", "nullable", false),
                input("b.small", "short", "nullable", true),
                input("b.seq", "long", "nullable", false),
                input("c.rate", "decimal", "nullable", true, "precision", 8, "scale", 6),
                input("c.price", "decimal", "nullable", false, "precision", 18, "scale", 10),
                input("c.qty", "decimal", "nullable", true, "precision", 19, "scale", 2),
                input("c.total", "decimal", "nullable", false, "precision", 38, "scale", 0),
                input("c.huge", "decimal", "nullable", true, "precision", 40, "scale", 5),
                input("d.code", "String", "nullable", false, "length", 1),
                input("d.account", "String", "nullable", false, "length", 20, "keyOf", "Account", "keyOwner", "d"),
                input("d.other", "String", "nullable", true, "length", 10, "keyOf", "Account", "keyOwner", "d"),
                input("d.note", "String", "nullable", true),
                input("e.side", "Side", "nullable", false, "members", List.of("BUY", "SELL")),
                input("e.tif", "Tif", "nullable", true, "members", List.of("GTC", "IOC", "FOK")));
    }

    @SuppressWarnings("unchecked")
    private static Field field(Map<String, Object> input) {
        boolean nullable = Boolean.TRUE.equals(input.get("nullable"));
        if (input.containsKey("elements"))
            return Field.array(nullable, ((List<Map<String, Object>>) input.get("elements")).stream().map(PushWireJavaTest::field).toList());
        if (input.containsKey("members")) {
            @SuppressWarnings("unchecked") var members = (List<String>) input.get("members");
            return new Field(Kind.ENUM, nullable, 0, null, members);
        }
        return switch ((String) input.get("type")) {
            case "boolean" -> new Field(Kind.BOOLEAN, nullable, 0, null, List.of());
            case "int", "short" -> new Field(Kind.INTEGER, nullable, 0, null, List.of());
            case "long" -> new Field(Kind.LONG, nullable, 0, null, List.of());
            case "decimal" -> new Field(Kind.DECIMAL, nullable, 0,
                    new PushDecimal((Integer) input.get("precision"), (Integer) input.get("scale")), List.of());
            case "String" -> new Field(Kind.STRING, nullable, (Integer) input.getOrDefault("length", 255), null, List.of());
            default -> {
                @SuppressWarnings("unchecked") var members = (List<String>) input.get("members");
                yield new Field(Kind.ENUM, nullable, 0, null, members);
            }
        };
    }

    private static Map<String, Object> group(String encoding, List<Map<String, Object>> inputs) {
        var services = new LinkedHashMap<String, Object>();
        services.put("first", Map.of("inputs", inputs));
        services.put("second", Map.of("inputs", inputs.subList(0, 3)));
        return Map.of("encoding", encoding, "services", services);
    }

    @Test public void layoutAndScope() {
        var group = group("binary", everyKind());
        String unit = PushWireJava.unitMembers(group);
        assertTrue(unit.contains("public boolean wireDecoders() { return true; }"));
        assertTrue(unit.contains("case 0: return \"Z,Z?,I,I?,J,D8.6?,D18.10,D19.2?,D38.0,D40.5?,S1,S20K,S10K?,S255?,E[BUY|SELL],E[GTC|IOC|FOK]?\";"));
        assertTrue(unit.contains("case \"second\": return 1;"));
        assertFalse("no runtime field table", unit.contains("schema.get(") || unit.contains("kind()"));
        assertFalse("hosted bytecode policy: no VarHandle, no catch", unit.contains("VarHandle") || unit.contains("catch"));
        assertEquals("protobuf groups keep the protobuf codec", "", PushWireJava.unitMembers(group("protobuf", everyKind())));
        var array = new ArrayList<>(everyKind());
        array.set(0, input("a.flag", "boolean", "dimensions", 1));
        assertEquals("an input the host rejects gets no decoder", "", PushWireJava.unitMembers(group("binary", array)));
    }

    /** Lane-like host side: what the lane accepts (ASCII strings within the length, word decimals), else throws. */
    private static final class LaneLike implements PushWire {
        @Override public Object key(int input, byte[] p, int at, int size, int maxLength) { return ascii(p, at, size, maxLength); }
        @Override public Object text(int input, byte[] p, int at, int size, int maxLength) { return ascii(p, at, size, maxLength); }
        @Override public Object decimal(int input, byte[] p, int at, PushDecimal type) { throw PushWire.invalid(); }

        private static String ascii(byte[] p, int at, int size, int maxLength) {
            if (size > maxLength) throw PushWire.invalid();
            for (int k = 0; k < size; k++) if (p[at + k] < 0) throw PushWire.invalid();
            return new String(p, at, size, StandardCharsets.ISO_8859_1);
        }
    }

    /** An array of per-call values whose elements carry every scalar kind, between two scalar inputs. */
    private static List<Map<String, Object>> withArray() {
        return List.of(
                input("a.id", "String", "nullable", false, "length", 8, "keyOf", "Account", "keyOwner", "a"),
                input("lines", "Line", "dimensions", 1, "nullable", true, "elements", List.of(
                        input("amount", "decimal", "nullable", true, "precision", 18, "scale", 3),
                        input("big", "decimal", "nullable", false, "precision", 38, "scale", 2),
                        input("code", "String", "nullable", true, "length", 3),
                        input("count", "int", "nullable", false),
                        input("flag", "boolean", "nullable", false),
                        input("kind", "Kind", "nullable", true, "members", List.of("A", "B")),
                        input("take", "long", "nullable", false))),
                input("z.note", "String", "nullable", true, "length", 4));
    }

    @Test public void arrayLayout() {
        String unit = PushWireJava.unitMembers(group("binary", withArray()));
        assertTrue(unit, unit.contains("case 0: return \"S8K,A[D18.3?,D38.2,S3?,I,Z,E[A|B]?,J]?,S4?\";"));
        assertTrue(unit, unit.contains("com.servpp.hosted.spi.PushWire.elementText(p, at, es, 3)"));
        assertFalse("hosted bytecode policy: no VarHandle, no catch", unit.contains("VarHandle") || unit.contains("catch"));
        for (var edit : List.<java.util.function.Consumer<Map<String, Object>>>of(
                array -> array.remove("elements"),
                array -> array.put("dimensions", 2),
                array -> array.put("elements", List.of()),
                array -> array.put("keyOf", "Line"),
                array -> array.put("elements", List.of(input("b", "long"), input("a", "long"))),
                array -> array.put("elements", List.of(input("a", "long", "dimensions", 1))),
                array -> array.put("elements", List.of(input("a.b", "long"))))) {
            var inputs = new ArrayList<>(withArray());
            var array = new LinkedHashMap<>(inputs.get(1));
            edit.accept(array);
            inputs.set(1, array);
            assertEquals("an array input the host rejects gets no decoder: " + array, "",
                    PushWireJava.unitMembers(group("binary", inputs)));
        }
    }

    @Test public void generatedArrayDecodersMatchBinary() throws Exception {
        matchBinary(withArray(), "ArrayDecoders", 1225);
    }

    @Test public void generatedDecodersMatchBinary() throws Exception {
        matchBinary(everyKind(), "Decoders", 416);
    }

    private void matchBinary(List<Map<String, Object>> inputs, String className, long seed) throws Exception {
        var fields = inputs.stream().map(PushWireJavaTest::field).toList();
        String source = PushWireJava.standalone("wiretest", className, group("binary", inputs));
        var dir = temporary.newFolder("src").toPath().resolve("wiretest");
        Files.createDirectories(dir);
        var file = dir.resolve(className + ".java");
        Files.writeString(file, source);
        var classes = temporary.newFolder("classes");
        assertEquals(source, 0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-classpath", System.getProperty("java.class.path"), "-d", classes.getPath(), file.toString()));
        int payloads = 0, accepted = 0, laneAccepted = 0;
        try (var loader = new URLClassLoader(new java.net.URL[]{classes.toURI().toURL()}, getClass().getClassLoader())) {
            var decoders = loader.loadClass("wiretest." + className);
            Method vector = decoders.getMethod("decodeVector", int.class, byte[].class, int.class, long[].class, PushWire.class);
            Method lane = decoders.getMethod("decodeLane", int.class, byte[].class, int.class, Object[].class, long[].class, PushWire.class);
            assertEquals(0, decoders.getMethod("wireIndex", String.class).invoke(null, "first"));
            var vectorWire = new PushWire.Vector(fields);
            var laneWire = new LaneLike();
            var random = new Random(seed);
            int n = fields.size();
            for (int c = 0; c < 30_000; c++) {
                Object[] values = values(fields, random);
                byte[] payload;
                try {
                    payload = PushEncoding.Binary.INSTANCE.encode(fields, values);
                } catch (RuntimeException unencodable) {
                    continue;
                }
                for (int m = 0; m <= 4; m++) {
                    byte[] bytes = m == 0 ? payload : mutate(payload, random);
                    int offset = random.nextInt(6);
                    byte[] framed = new byte[offset + bytes.length];
                    random.nextBytes(framed);
                    System.arraycopy(bytes, 0, framed, offset, bytes.length);
                    payloads++;
                    String context = "case " + c + " mutation " + m + " " + Arrays.toString(bytes);
                    long[] expectedWords = new long[2 * n], words = new long[2 * n];
                    Object[] expected = null, actual = null;
                    String expectedError = null, actualError = null;
                    try {
                        expected = PushEncoding.Binary.INSTANCE.decodeVector(fields, framed, offset, expectedWords);
                    } catch (RuntimeException e) {
                        expectedError = e.getClass().getName() + ":" + e.getMessage();
                    }
                    try {
                        actual = (Object[]) vector.invoke(null, 0, framed, offset, words, vectorWire);
                    } catch (InvocationTargetException e) {
                        actualError = e.getCause().getClass().getName() + ":" + e.getCause().getMessage();
                    }
                    assertEquals("vector outcome " + context, expectedError, actualError);
                    Object[] laneValues = new Object[n];
                    long[] laneWords = new long[2 * n];
                    boolean laneOk;
                    try {
                        lane.invoke(null, 0, framed, offset, laneValues, laneWords, laneWire);
                        laneOk = true;
                    } catch (InvocationTargetException e) {
                        // an element decimal outside its range throws the Binary decoder's own exception in both forms
                        if (!(e.getCause() instanceof ArithmeticException && expectedError != null
                                && expectedError.startsWith(ArithmeticException.class.getName())))
                            assertEquals(IllegalArgumentException.class, e.getCause().getClass());
                        laneOk = false;
                    }
                    if (expectedError != null) {
                        assertFalse("lane accepts what Binary rejects " + context, laneOk);
                        continue;
                    }
                    accepted++;
                    assertArrayEquals("vector values " + context, expected, actual);
                    assertArrayEquals("vector words " + context, expectedWords, words);
                    boolean plain = true;
                    for (int i = 0; i < n; i++) {
                        Object value = expected[i];
                        if (value instanceof BigDecimal) plain = false;
                        if (value instanceof String text && fields.get(i).kind() == Kind.STRING
                                && (!text.chars().allMatch(ch -> ch < 0x80) || text.length() > fields.get(i).length())) plain = false;
                    }
                    assertEquals("lane accepts exactly the plain payloads " + context, plain, laneOk);
                    if (laneOk) {
                        laneAccepted++;
                        for (int i = 0; i < n; i++) {
                            Object value = laneValues[i];
                            if (value == PushWire.INT) value = (int) laneWords[2 * i];
                            else if (value == PushWire.LONG) value = laneWords[2 * i];
                            else if (value == PushEncoding.WORD) {
                                assertEquals(expectedWords[2 * i], laneWords[2 * i]);
                                assertEquals(expectedWords[2 * i + 1], laneWords[2 * i + 1]);
                            }
                            if (value instanceof Object[][] rows)
                                assertTrue("lane value " + i + " " + context, Arrays.deepEquals((Object[][]) expected[i], rows));
                            else assertEquals("lane value " + i + " " + context, expected[i], value);
                        }
                    }
                    var plainValues = new Object[n];
                    for (int i = 0; i < n; i++)
                        plainValues[i] = actual[i] == PushEncoding.WORD
                                ? new BigDecimal(BigInteger.valueOf(words[2 * i]), fields.get(i).decimal().scale()) : actual[i];
                    assertArrayEquals("round trip " + context, bytes, PushEncoding.Binary.INSTANCE.encode(fields, plainValues));
                }
            }
        }
        System.out.printf("WIRE_KINDS payloads=%d accepted=%d laneAccepted=%d%n", payloads, accepted, laneAccepted);
        assertTrue(accepted > 10_000 && laneAccepted > 1_000);
    }

    private static final String[] ODD = {"é", "中", "ß", "€", "ÿ"};

    private static Object[] values(List<Field> fields, Random random) {
        var values = new Object[fields.size()];
        for (int i = 0; i < values.length; i++) {
            var field = fields.get(i);
            if (field.nullable() && random.nextInt(6) == 0) continue;
            values[i] = switch (field.kind()) {
                case ARRAY -> {
                    var rows = new Object[random.nextInt(4)][];
                    for (int r = 0; r < rows.length; r++)
                        rows[r] = r > 0 && random.nextInt(4) == 0 ? rows[r - 1].clone() : values(field.elements(), random);
                    yield rows;
                }
                case BOOLEAN -> random.nextBoolean();
                case INTEGER -> random.nextInt(4) == 0 ? (Object) Integer.MIN_VALUE : (Object) random.nextInt();
                case LONG -> random.nextInt(4) == 0 ? (Object) Long.MAX_VALUE : (Object) random.nextLong();
                case ENUM -> field.members().get(random.nextInt(field.members().size()));
                case DECIMAL -> {
                    int precision = field.decimal().precision();
                    int digits = random.nextInt(3) == 0 ? precision : 1 + random.nextInt(Math.min(precision, 18));
                    var unscaled = new BigInteger(digits * 4, random).mod(BigInteger.TEN.pow(digits));
                    yield new BigDecimal(random.nextBoolean() ? unscaled : unscaled.negate(), field.decimal().scale());
                }
                case STRING -> {
                    var text = new StringBuilder();
                    int size = random.nextInt(field.length() + 1);
                    boolean odd = random.nextInt(5) == 0;
                    for (int k = 0; k < size && k < 40; k++)
                        text.append(odd && random.nextBoolean() ? ODD[random.nextInt(ODD.length)] : (char) ('!' + random.nextInt(94)));
                    yield text.toString();
                }
            };
        }
        return values;
    }

    private static byte[] mutate(byte[] payload, Random random) {
        byte[] bytes = payload.clone();
        switch (random.nextInt(5)) {
            case 0 -> bytes = Arrays.copyOf(payload, random.nextInt(Math.max(1, payload.length)));
            case 1 -> bytes = Arrays.copyOf(payload, payload.length + 1 + random.nextInt(3));
            case 2 -> { if (bytes.length > 0) bytes[random.nextInt(bytes.length)] ^= (byte) (1 << random.nextInt(8)); }
            case 3 -> { if (bytes.length > 0) bytes[random.nextInt(bytes.length)] = (byte) (random.nextBoolean() ? 2 : 0xFF); }
            default -> {
                if (bytes.length >= 4) {
                    int at = random.nextInt(bytes.length - 3);
                    int value = random.nextBoolean() ? -1 : random.nextInt(64);
                    bytes[at] = (byte) (value >>> 24); bytes[at + 1] = (byte) (value >>> 16);
                    bytes[at + 2] = (byte) (value >>> 8); bytes[at + 3] = (byte) value;
                }
            }
        }
        return bytes;
    }
}
