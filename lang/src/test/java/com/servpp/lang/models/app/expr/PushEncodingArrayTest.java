package com.servpp.lang.models.app.expr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import com.servpp.hosted.spi.PushDecimal;
import com.servpp.hosted.spi.PushEncoding;
import com.servpp.hosted.spi.PushEncoding.Field;
import com.servpp.hosted.spi.PushEncoding.Kind;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.Test;

/**
 * An array of per-call values on the push wire: values round-trip in both encodings (null and empty apart, element
 * order and duplicates kept, nullable element fields, 18- and 38-digit decimals with their scale, enums, strings at their
 * length bound), the byte forms are fixed, and every malformed frame is PUSH_ENCODING_INVALID.
 */
public class PushEncodingArrayTest {
    static final List<Field> ELEMENTS = List.of(
            new Field(Kind.DECIMAL, true, 0, new PushDecimal(18, 3), List.of()),
            new Field(Kind.DECIMAL, false, 0, new PushDecimal(38, 2), List.of()),
            new Field(Kind.STRING, true, 3, null, List.of()),
            new Field(Kind.ENUM, false, 0, null, List.of("A", "B")),
            new Field(Kind.BOOLEAN, false, 0, null, List.of()),
            new Field(Kind.LONG, false, 0, null, List.of()));
    static final List<Field> SCHEMA = List.of(new Field(Kind.STRING, false, 8, null, List.of()), Field.array(true, ELEMENTS),
            new Field(Kind.INTEGER, false, 0, null, List.of()));
    static final List<Field> SIMPLE = List.of(Field.array(true, List.of(new Field(Kind.LONG, false, 0, null, List.of()))));

    static Object[] row(String small, String wide, String text, String member, boolean flag, long count) {
        return new Object[] {small == null ? null : new BigDecimal(small), new BigDecimal(wide), text, member, flag, count};
    }

    static final List<Object[][]> ARRAYS = Arrays.asList(
            null,
            new Object[0][],
            new Object[][] {row("1.250", "0.01", "abc", "B", true, 3)},
            new Object[][] {row(null, "123456789012345678901234567890123456.78", null, "A", false, -1),
                    row("999999999999999.999", "-0.50", "", "B", true, Long.MAX_VALUE),
                    row("-0.001", "0.00", "ééé", "A", false, 0)},
            new Object[][] {row("2.000", "1.00", "x", "A", true, 7), row("2.000", "1.00", "x", "A", true, 7)});

    @Test public void arraysRoundTripInBothEncodings() {
        for (var encoding : List.of(PushEncoding.named("binary"), PushEncoding.named("protobuf")))
            for (Object[][] rows : ARRAYS) {
                Object[] values = {"k", rows, 5};
                var decoded = encoding.decode(SCHEMA, encoding.encode(SCHEMA, values));
                assertEquals("k", decoded.get(0));
                assertEquals(5, decoded.get(2));
                if (rows == null) { assertNull(decoded.get(1)); continue; }
                Object[][] back = (Object[][]) decoded.get(1);
                assertEquals(rows.length, back.length);
                for (int r = 0; r < rows.length; r++) {
                    assertArrayEquals(encoding + " row " + r, rows[r], back[r]);
                    for (int k = 0; k < 2; k++)
                        if (rows[r][k] != null) assertEquals(((BigDecimal) rows[r][k]).scale(), ((BigDecimal) back[r][k]).scale());
                }
            }
    }

    @Test public void byteFormsAreFixed() {
        var binary = PushEncoding.named("binary");
        var protobuf = PushEncoding.named("protobuf");
        assertEquals("0000000000", hex(binary.encode(SIMPLE, new Object[] {null})));
        assertEquals("0100000000", hex(binary.encode(SIMPLE, new Object[] {new Object[0][]})));
        assertEquals("01000000020000000000000003fffffffffffffffe",
                hex(binary.encode(SIMPLE, new Object[] {new Object[][] {{3L}, {-2L}}})));
        assertEquals("", hex(protobuf.encode(SIMPLE, new Object[] {null})));
        assertEquals("0a00", hex(protobuf.encode(SIMPLE, new Object[] {new Object[0][]})));
        assertEquals("0a040a020806", hex(protobuf.encode(SIMPLE, new Object[] {new Object[][] {{3L}}})));
    }

    @Test public void stringElementsKeepTheirLengthBound() {
        var binary = PushEncoding.named("binary");
        Object[] tooLong = {"k", new Object[][] {row(null, "1.00", "abcd", "A", false, 0)}, 0};
        assertInvalid(() -> binary.encode(SCHEMA, tooLong));
        assertInvalid(() -> PushEncoding.named("protobuf").encode(SCHEMA, tooLong));
        // a hand-made frame whose element string is one byte over the bound
        var frame = ByteBuffer.allocate(64).put((byte) 1).putInt(1).put((byte) 0).put(new byte[24])
                .put((byte) 1).putInt(4).put("abcd".getBytes()).putInt(0).put((byte) 0).putLong(0);
        byte[] bytes = Arrays.copyOf(frame.array(), frame.position());
        assertInvalid(() -> binary.decode(List.of(SCHEMA.get(1)), bytes));
    }

    @Test public void malformedBinaryFramesAreInvalid() {
        var binary = PushEncoding.named("binary");
        byte[] good = binary.encode(SIMPLE, new Object[] {new Object[][] {{3L}, {4L}}});
        assertEquals(2, ((Object[][]) binary.decode(SIMPLE, good).getFirst()).length);
        for (byte[] bad : List.of(
                frame(1, -1),                                    // negative count
                frame(1, Integer.MAX_VALUE),                     // count far beyond the frame
                frame(1, 3, 3L, 4L),                             // count beyond the remaining bytes
                frame(0, 1, 3L),                                 // a count under a null flag, an element after it
                frame(0, 1),                                     // a count under a null flag, nothing after it
                Arrays.copyOf(good, good.length - 3),            // truncated inside an element
                Arrays.copyOf(good, good.length + 1),            // a trailing byte
                new byte[] {1, 0, 0}))                           // truncated count
            assertInvalid(() -> binary.decode(SIMPLE, bad));
    }

    @Test public void malformedProtobufArraysAreInvalid() {
        var protobuf = PushEncoding.named("protobuf");
        List<Field> two = List.of(Field.array(false, List.of(new Field(Kind.LONG, false, 0, null, List.of()),
                new Field(Kind.LONG, false, 0, null, List.of()))));
        assertEquals(1, ((Object[][]) protobuf.decode(two, HexFormat.of().parseHex("0a060a0408011002")).getFirst()).length);
        for (String bad : List.of(
                "0a060a0410020801",     // element fields not rising
                "0a040a020801",         // a non-nullable element field missing
                "0a040a020a00",         // element field with the wrong wire type
                "0a0412020801",         // element under a field number other than 1
                "0a060a04080110"))      // truncated inside an element
            assertInvalid(() -> protobuf.decode(two, HexFormat.of().parseHex(bad)));
    }

    static byte[] frame(int flag, int count, long... values) {
        var out = ByteBuffer.allocate(5 + 8 * values.length).put((byte) flag).putInt(count);
        for (long value : values) out.putLong(value);
        return out.array();
    }

    static void assertInvalid(org.junit.function.ThrowingRunnable action) {
        assertEquals("PUSH_ENCODING_INVALID", assertThrows(IllegalArgumentException.class, action).getMessage());
    }

    static String hex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }
}
