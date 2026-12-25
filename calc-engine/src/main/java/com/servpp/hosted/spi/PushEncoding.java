package com.servpp.hosted.spi;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.WireFormat;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Encodes one compiler-ordered projection. Its schema is supplied by the deployment. */
public interface PushEncoding {
    /**
     * The wire kinds. {@code ARRAY} is a one-dimensional array of per-call values: each element is a row of
     * {@link Field#elements()} values (never itself an array). In memory an array value is {@code Object[][]} (one
     * {@code Object[]} per element, in element-field order, never null; values boxed as the scalar kinds decode them)
     * or null.
     */
    enum Kind { BOOLEAN, INTEGER, LONG, DECIMAL, STRING, ENUM, ARRAY }

    /** Remembers recently decoded ASCII strings of one field so repeated values do not allocate. Never part of equality. */
    final class Interned {
        private final String[] table = new String[16];
        @Override public boolean equals(Object other) { return other instanceof Interned; }
        @Override public int hashCode() { return 0; }

        String get(byte[] bytes, int offset, int size) {
            int hash = size;
            boolean ascii = true;
            for (int i = 0; i < size; i++) {
                byte b = bytes[offset + i];
                ascii &= b >= 0;
                hash = hash * 31 + b;
            }
            if (!ascii) return null;
            int slot = (hash ^ (hash >>> 4)) & 15;
            String cached = table[slot];
            if (cached != null && cached.length() == size) {
                int i = 0;
                while (i < size && cached.charAt(i) == bytes[offset + i]) i++;
                if (i == size) return cached;
            }
            String text = new String(bytes, offset, size, StandardCharsets.ISO_8859_1);
            // Fill once, never overwrite: the table is shared by every caller thread decoding this field, and a
            // write per miss (unique ids, account keys) made its cache line bounce between all of them.
            if (cached == null) table[slot] = text;
            return text;
        }
    }

    /**
     * One input of a service schema. {@code elements} is the element schema of an {@code ARRAY} field (non-empty,
     * no element is an array) and empty for every other kind.
     */
    record Field(Kind kind, boolean nullable, int length, PushDecimal decimal, List<String> members, List<Field> elements,
                 Interned interned) {
        public Field(Kind kind, boolean nullable, int length, PushDecimal decimal, List<String> members) {
            this(kind, nullable, length, decimal, members, List.of(), new Interned());
        }

        public Field(Kind kind, boolean nullable, int length, PushDecimal decimal, List<String> members, Interned interned) {
            this(kind, nullable, length, decimal, members, List.of(), interned);
        }

        public Field(Kind kind, boolean nullable, int length, PushDecimal decimal, List<String> members, List<Field> elements) {
            this(kind, nullable, length, decimal, members, elements, new Interned());
        }

        /** An array of per-call values whose elements have the given fields, in element-field order. */
        public static Field array(boolean nullable, List<Field> elements) {
            return new Field(Kind.ARRAY, nullable, 0, null, List.of(), elements);
        }

        public Field {
            members = List.copyOf(members);
            elements = List.copyOf(elements);
            if (kind == null || (kind == Kind.STRING && length <= 0)
                    || (kind == Kind.DECIMAL) != (decimal != null)
                    || (kind == Kind.ENUM) != !members.isEmpty()
                    || (kind == Kind.ARRAY) == elements.isEmpty()
                    || elements.stream().anyMatch(element -> element.kind() == Kind.ARRAY))
                throw new IllegalArgumentException("Invalid push field declaration");
        }

        /** The fixed width of a scalar field (a string: its upper bound); an array has none. */
        int width() {
            return switch (kind) {
                case BOOLEAN -> 1;
                case INTEGER, ENUM -> Integer.BYTES;
                case LONG -> Long.BYTES;
                case DECIMAL -> decimal.width();
                case STRING -> Math.multiplyExact(Integer.BYTES, Math.addExact(length, 1));
                case ARRAY -> throw new IllegalStateException("An array push field has no fixed width");
            };
        }

        /** The fewest bytes one binary element of an array takes: fixed widths, a string's length word, the flags. */
        int elementMinimum() {
            int size = 0;
            for (var element : elements)
                size += (element.nullable() ? 1 : 0) + (element.kind() == Kind.STRING ? Integer.BYTES : element.width());
            return size;
        }

        int ordinal(Object value) {
            int ordinal = members.indexOf(value);
            if (ordinal < 0) throw invalid();
            return ordinal;
        }

        String member(int ordinal) {
            if (ordinal < 0 || ordinal >= members.size()) throw invalid();
            return members.get(ordinal);
        }

        String string(Object value) {
            if (!(value instanceof String text) || text.codePointCount(0, text.length()) > length)
                throw invalid();
            utf8(text);
            return text;
        }
    }

    byte[] encode(List<Field> schema, List<?> values);

    /** As above for a value array, in schema order. */
    default byte[] encode(List<Field> schema, Object[] values) { return encode(schema, java.util.Arrays.asList(values)); }
    List<Object> decode(List<Field> schema, byte[] payload);

    /** Marks a decimal input that was decoded into the caller's word buffer instead of a BigDecimal. */
    Object WORD = new Object() { @Override public String toString() { return "WORD"; } };

    /** As above; narrow decimals land in words[2i] (low) and words[2i+1] (high) and values[i] is WORD. */
    default Object[] decodeVector(List<Field> schema, byte[] payload, int offset, long[] words) {
        return decodeVector(schema, payload, offset);
    }

    /** Decodes the payload that starts at offset and runs to the end of the array. */
    default Object[] decodeVector(List<Field> schema, byte[] payload, int offset) {
        return decode(schema, offset == 0 ? payload : java.util.Arrays.copyOfRange(payload, offset, payload.length)).toArray();
    }

    static PushEncoding named(String name) {
        return switch (name) {
            case "binary" -> Binary.INSTANCE;
            case "protobuf" -> Protobuf.INSTANCE;
            default -> throw new IllegalArgumentException("Unknown push encoding " + name);
        };
    }

    enum Binary implements PushEncoding {
        INSTANCE;

        @Override public byte[] encode(List<Field> schema, List<?> values) {
            return encode(schema, values.toArray());
        }

        /** Exact-size writer: ASCII strings are copied byte for byte, decimals go straight into the array. */
        @Override public byte[] encode(List<Field> schema, Object[] values) {
            int count = schema.size();
            if (values.length != count) throw invalid();
            int size = 0;
            Object[] encoded = null;
            for (int i = 0; i < count; i++) {
                var field = schema.get(i);
                var value = values[i];
                if (value == null && !field.nullable()) throw invalid();
                if (field.nullable()) size++;
                if (field.kind() == Kind.ARRAY) {
                    if (encoded == null) encoded = new Object[count];
                    byte[] bytes = array(field, value);
                    encoded[i] = bytes;
                    size = Math.addExact(size, bytes.length);
                    continue;
                }
                if (field.kind() != Kind.STRING) {
                    size += field.width();
                    continue;
                }
                size += Integer.BYTES;
                if (value == null) continue;
                if (!(value instanceof String text)) throw invalid();
                int length = text.length();
                if (isAscii(text)) {
                    if (length > field.length()) throw invalid();
                    size += length;
                } else {
                    if (encoded == null) encoded = new Object[count];
                    var bytes = utf8(field.string(value));
                    encoded[i] = bytes;
                    size += bytes.remaining();
                }
            }
            byte[] out = new byte[size];
            int at = 0;
            for (int i = 0; i < count; i++) {
                var field = schema.get(i);
                var value = values[i];
                if (field.nullable()) out[at++] = (byte) (value == null ? 0 : 1);
                switch (field.kind()) {
                    case STRING -> {
                        if (value == null) {
                            INT.set(out, at, 0);
                            at += Integer.BYTES;
                        } else if (encoded != null && encoded[i] instanceof ByteBuffer bytes) {
                            INT.set(out, at, bytes.remaining());
                            at += Integer.BYTES;
                            int n = bytes.remaining();
                            bytes.get(out, at, n);
                            at += n;
                        } else {
                            String text = (String) value;
                            int n = text.length();
                            INT.set(out, at, n);
                            at += Integer.BYTES;
                            text.getBytes(0, n, out, at);
                            at += n;
                        }
                    }
                    case BOOLEAN -> { if (value != null) out[at] = (byte) ((Boolean) value ? 1 : 0); at += 1; }
                    case INTEGER -> { if (value != null) INT.set(out, at, (int) (Integer) value); at += Integer.BYTES; }
                    case LONG -> { if (value != null) LONG.set(out, at, (long) (Long) value); at += Long.BYTES; }
                    case ENUM -> { if (value != null) INT.set(out, at, field.ordinal(value)); at += Integer.BYTES; }
                    case DECIMAL -> {
                        int width = field.width();
                        if (value != null) field.decimal().write(out, at, (BigDecimal) value);
                        at += width;
                    }
                    case ARRAY -> {
                        byte[] bytes = (byte[]) encoded[i];
                        System.arraycopy(bytes, 0, out, at, bytes.length);
                        at += bytes.length;
                    }
                }
            }
            return out;
        }

        /**
         * An array after its flag: a big-endian 32-bit element count, then every element's fields by the scalar rules.
         * A null array is a zero count (after flag 0), so each value has exactly one byte form.
         */
        private byte[] array(Field field, Object value) {
            if (value == null) return new byte[Integer.BYTES];
            if (!(value instanceof Object[][] rows)) throw invalid();
            var parts = new byte[rows.length][];
            int size = Integer.BYTES;
            for (int r = 0; r < rows.length; r++) {
                if (rows[r] == null) throw invalid();
                parts[r] = encode(field.elements(), rows[r]);
                size = Math.addExact(size, parts[r].length);
            }
            byte[] out = new byte[size];
            INT.set(out, 0, rows.length);
            int at = Integer.BYTES;
            for (byte[] part : parts) {
                System.arraycopy(part, 0, out, at, part.length);
                at += part.length;
            }
            return out;
        }

        private static boolean isAscii(String text) {
            for (int i = 0, n = text.length(); i < n; i++) if (text.charAt(i) >= 0x80) return false;
            return true;
        }

        /** The previous ByteBuffer writer, kept as the reference for byte-for-byte equivalence tests. */
        public byte[] encodeReference(List<Field> schema, List<?> values) {
            if (schema.stream().anyMatch(field -> field.kind() == Kind.ARRAY))
                throw new UnsupportedOperationException("The reference writer predates array fields");
            checkArity(schema, values);
            var out = ByteBuffer.allocate(size(schema));
            for (int i = 0; i < schema.size(); i++) {
                var field = schema.get(i);
                var value = values.get(i);
                if (field.nullable()) out.put((byte) (value == null ? 0 : 1));
                if (field.kind() == Kind.STRING) {
                    if (value != null) write(field, value, out);
                    else out.putInt(0);
                    continue;
                }
                int end = out.position() + field.width();
                if (value != null) write(field, value, out);
                out.position(end);
            }
            return java.util.Arrays.copyOf(out.array(), out.position());
        }

        @Override public List<Object> decode(List<Field> schema, byte[] payload) {
            return java.util.Collections.unmodifiableList(java.util.Arrays.asList(decodeVector(schema, payload, 0)));
        }

        @Override public Object[] decodeVector(List<Field> schema, byte[] payload, int offset) {
            return decodeVector(schema, payload, offset, null);
        }

        private static final long[] POW10 = {1L, 10L, 100L, 1000L, 10000L, 100000L, 1000000L, 10000000L, 100000000L,
            1000000000L, 10000000000L, 100000000000L, 1000000000000L, 10000000000000L, 100000000000000L,
            1000000000000000L, 10000000000000000L, 100000000000000000L, 1000000000000000000L};

        @Override public Object[] decodeVector(List<Field> schema, byte[] payload, int offset, long[] words) {
            var values = new Object[schema.size()];
            int at;
            try {
                at = decodeFields(schema, payload, offset, values, words, false);
            } catch (ArrayIndexOutOfBoundsException truncated) {
                throw invalid();
            }
            if (at != payload.length) throw invalid();
            return values;
        }

        /**
         * Decodes the fields of one schema (a service, or the element schema of an array) starting at {@code at} into
         * values; returns the offset after the last field. An element's strings are not interned and its decimals are
         * never words.
         */
        private static int decodeFields(List<Field> schema, byte[] payload, int at, Object[] values, long[] words,
                                        boolean element) {
            for (int i = 0, count = schema.size(); i < count; i++) {
                var field = schema.get(i);
                boolean present = true;
                if (field.nullable()) present = flag(payload[at++]);
                if (field.kind() == Kind.ARRAY) {
                    int size = (int) INT.get(payload, at);
                    at += Integer.BYTES;
                    if (!present) {
                        if (size != 0) throw invalid();
                        continue;
                    }
                    var elements = field.elements();
                    if (size < 0 || size > (payload.length - at) / field.elementMinimum()) throw invalid();
                    var rows = new Object[size][];
                    for (int r = 0; r < size; r++) {
                        var row = new Object[elements.size()];
                        at = decodeFields(elements, payload, at, row, null, true);
                        rows[r] = row;
                    }
                    values[i] = rows;
                    continue;
                }
                if (field.kind() == Kind.STRING) {
                    int size = (int) INT.get(payload, at);
                    at += Integer.BYTES;
                    if (size < 0 || size > payload.length - at || !present && size != 0) throw invalid();
                    if (present) values[i] = element ? PushWire.elementText(payload, at, size, field.length())
                            : text(field, payload, at, size);
                    at += size;
                    continue;
                }
                int end = at + field.width();
                if (end > payload.length) throw invalid();
                if (present) {
                    int used;
                    switch (field.kind()) {
                        case BOOLEAN -> { values[i] = flag(payload[at]); used = 1; }
                        case INTEGER -> { values[i] = (int) INT.get(payload, at); used = Integer.BYTES; }
                        case LONG -> { values[i] = (long) LONG.get(payload, at); used = Long.BYTES; }
                        case ENUM -> { values[i] = field.member((int) INT.get(payload, at)); used = Integer.BYTES; }
                        default -> {
                            var type = field.decimal();
                            used = field.width();
                            if (words != null && type.precision() <= 38) {
                                long low, high;
                                if (type.precision() <= 18) {
                                    low = (long) LONG.get(payload, at);
                                    high = low >> 63;
                                } else {
                                    high = (long) LONG.get(payload, at);
                                    low = (long) LONG.get(payload, at + Long.BYTES);
                                }
                                long bound = POW10[Math.min(type.precision(), 18)];
                                if (high == low >> 63 && low > -bound && low < bound) {
                                    words[2 * i] = low;
                                    words[2 * i + 1] = high;
                                    values[i] = WORD;
                                    break;
                                }
                            }
                            values[i] = type.read(payload, at);
                        }
                    }
                    for (int k = at + used; k < end; k++) if (payload[k] != 0) throw invalid();
                } else {
                    for (int k = at; k < end; k++) if (payload[k] != 0) throw invalid();
                }
                at = end;
            }
            return at;
        }

        /**
         * A present string field of {@code size} bytes at {@code offset} (already within the payload): ASCII through the
         * field's cache, anything else as checked UTF-8. Shared with the generated decoders ({@link PushWire.Vector}).
         */
        static String text(Field field, byte[] payload, int offset, int size) {
            String text = field.interned().get(payload, offset, size);
            if (text != null) {
                if (size > field.length()) throw invalid();
                return text;
            }
            try {
                text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload, offset, size)).toString();
            } catch (CharacterCodingException malformed) {
                throw invalid();
            }
            return field.string(text);
        }

        private static final java.lang.invoke.VarHandle INT =
                java.lang.invoke.MethodHandles.byteArrayViewVarHandle(int[].class, java.nio.ByteOrder.BIG_ENDIAN);
        private static final java.lang.invoke.VarHandle LONG =
                java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.BIG_ENDIAN);

        private static int size(List<Field> schema) {
            int size = 0;
            for (Field field : schema)
                size = Math.addExact(size, Math.addExact(field.width(), field.nullable() ? 1 : 0));
            // Upper bound only: strings are not padded on the wire.
            return size;
        }

        private static void write(Field field, Object value, ByteBuffer out) {
            switch (field.kind()) {
                case BOOLEAN -> out.put((byte) ((Boolean) value ? 1 : 0));
                case INTEGER -> out.putInt((Integer) value);
                case LONG -> out.putLong((Long) value);
                case DECIMAL -> field.decimal().write(out, (BigDecimal) value);
                case ENUM -> out.putInt(field.ordinal(value));
                case STRING -> {
                    var text = utf8(field.string(value));
                    out.putInt(text.remaining());
                    out.put(text);
                }
            }
        }

        private static Object read(Field field, ByteBuffer in, int end) {
            return switch (field.kind()) {
                case BOOLEAN -> flag(in.get());
                case INTEGER -> in.getInt();
                case LONG -> in.getLong();
                case DECIMAL -> field.decimal().read(in);
                case ENUM -> field.member(in.getInt());
                case STRING -> {
                    int size = in.getInt();
                    if (size < 0 || size > end - in.position()) throw invalid();
                    try {
                        String text = StandardCharsets.UTF_8.newDecoder().decode(in.slice(in.position(), size)).toString();
                        in.position(in.position() + size);
                        yield field.string(text);
                    } catch (CharacterCodingException malformed) {
                        throw invalid();
                    }
                }
                case ARRAY -> throw invalid();
            };
        }

        private static boolean flag(byte value) {
            if (value == 0) return false;
            if (value == 1) return true;
            throw invalid();
        }
    }

    enum Protobuf implements PushEncoding {
        INSTANCE;

        @Override public byte[] encode(List<Field> schema, List<?> values) {
            checkArity(schema, values);
            var bytes = new ByteArrayOutputStream();
            var out = CodedOutputStream.newInstance(bytes);
            try {
                for (int i = 0; i < schema.size(); i++) {
                    Object value = values.get(i);
                    if (value != null) write(out, i + 1, schema.get(i), value);
                }
                out.flush();
                return bytes.toByteArray();
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
        }

        @Override public List<Object> decode(List<Field> schema, byte[] payload) {
            var in = CodedInputStream.newInstance(payload);
            var values = new ArrayList<Object>(Collections.nCopies(schema.size(), null));
            int previous = 0;
            try {
                while (!in.isAtEnd()) {
                    int tag = in.readTag();
                    int number = WireFormat.getTagFieldNumber(tag);
                    if (number <= previous || number > schema.size()) throw invalid();
                    var field = schema.get(number - 1);
                    if (WireFormat.getTagWireType(tag) != wireType(field.kind())) throw invalid();
                    values.set(number - 1, read(in, field));
                    previous = number;
                }
            } catch (IOException malformed) {
                throw invalid();
            }
            checkArity(schema, values);
            return Collections.unmodifiableList(values);
        }

        private static int wireType(Kind kind) {
            return switch (kind) {
                case BOOLEAN, INTEGER, LONG, ENUM -> WireFormat.WIRETYPE_VARINT;
                case DECIMAL, STRING, ARRAY -> WireFormat.WIRETYPE_LENGTH_DELIMITED;
            };
        }

        private static void write(CodedOutputStream out, int number, Field field, Object value) throws IOException {
            switch (field.kind()) {
                case BOOLEAN -> out.writeBool(number, (Boolean) value);
                case INTEGER -> out.writeSInt32(number, (Integer) value);
                case LONG -> out.writeSInt64(number, (Long) value);
                case DECIMAL -> {
                    var units = ByteBuffer.allocate(field.width());
                    field.decimal().write(units, (BigDecimal) value);
                    out.writeByteArray(number, units.array());
                }
                case ENUM -> out.writeEnum(number, field.ordinal(value));
                case STRING -> out.writeString(number, field.string(value));
                case ARRAY -> {
                    // One length-delimited field; inside, each element is field 1 (length-delimited) holding the
                    // element's fields by the top-level rules. An empty array is the field with length 0.
                    if (!(value instanceof Object[][] rows)) throw invalid();
                    var content = new ByteArrayOutputStream();
                    var inner = CodedOutputStream.newInstance(content);
                    for (Object[] row : rows) {
                        if (row == null) throw invalid();
                        inner.writeByteArray(1, INSTANCE.encode(field.elements(), java.util.Arrays.asList(row)));
                    }
                    inner.flush();
                    out.writeByteArray(number, content.toByteArray());
                }
            }
        }

        private static Object read(CodedInputStream in, Field field) throws IOException {
            return switch (field.kind()) {
                case BOOLEAN -> in.readBool();
                case INTEGER -> in.readSInt32();
                case LONG -> in.readSInt64();
                case DECIMAL -> {
                    byte[] units = in.readByteArray();
                    if (units.length != field.width()) throw invalid();
                    yield field.decimal().read(ByteBuffer.wrap(units));
                }
                case ENUM -> field.member(in.readEnum());
                case STRING -> field.string(in.readStringRequireUtf8());
                case ARRAY -> {
                    var content = CodedInputStream.newInstance(in.readByteArray());
                    var rows = new ArrayList<Object[]>();
                    while (!content.isAtEnd()) {
                        if (content.readTag() != ELEMENT_TAG) throw invalid();
                        rows.add(INSTANCE.decode(field.elements(), content.readByteArray()).toArray());
                    }
                    yield rows.toArray(new Object[0][]);
                }
            };
        }

        /** Field number 1, wire type 2 (length-delimited): the only tag an array's content may hold. */
        private static final int ELEMENT_TAG = 1 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED;
    }

    private static ByteBuffer utf8(String text) {
        try {
            return StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
        } catch (CharacterCodingException malformed) {
            throw invalid();
        }
    }

    private static void checkArity(List<Field> schema, List<?> values) {
        if (schema.size() != values.size()) throw invalid();
        for (int i = 0; i < schema.size(); i++)
            if (values.get(i) == null && !schema.get(i).nullable()) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("PUSH_ENCODING_INVALID");
    }
}
