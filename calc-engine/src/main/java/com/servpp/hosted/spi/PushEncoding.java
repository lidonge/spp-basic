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
    enum Kind { BOOLEAN, INTEGER, LONG, DECIMAL, STRING, ENUM }

    record Field(Kind kind, boolean nullable, int length, PushDecimal decimal, List<String> members) {
        public Field {
            members = List.copyOf(members);
            if (kind == null || (kind == Kind.STRING && length <= 0)
                    || (kind == Kind.DECIMAL) != (decimal != null)
                    || (kind == Kind.ENUM) != !members.isEmpty())
                throw new IllegalArgumentException("Invalid push field declaration");
        }

        int width() {
            return switch (kind) {
                case BOOLEAN -> 1;
                case INTEGER, ENUM -> Integer.BYTES;
                case LONG -> Long.BYTES;
                case DECIMAL -> decimal.width();
                case STRING -> Math.multiplyExact(Integer.BYTES, Math.addExact(length, 1));
            };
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
    List<Object> decode(List<Field> schema, byte[] payload);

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
            checkArity(schema, values);
            var out = ByteBuffer.allocate(size(schema));
            for (int i = 0; i < schema.size(); i++) {
                var field = schema.get(i);
                var value = values.get(i);
                if (field.nullable()) out.put((byte) (value == null ? 0 : 1));
                int end = out.position() + field.width();
                if (value != null) write(field, value, out);
                out.position(end);
            }
            return out.array();
        }

        @Override public List<Object> decode(List<Field> schema, byte[] payload) {
            if (payload.length != size(schema)) throw invalid();
            var in = ByteBuffer.wrap(payload);
            var values = new ArrayList<>(schema.size());
            for (var field : schema) {
                boolean present = !field.nullable() || flag(in.get());
                int end = in.position() + field.width();
                values.add(present ? read(field, in, end) : null);
                while (in.position() < end) if (in.get() != 0) throw invalid();
            }
            return Collections.unmodifiableList(values);
        }

        private static int size(List<Field> schema) {
            int size = 0;
            for (Field field : schema)
                size = Math.addExact(size, Math.addExact(field.width(), field.nullable() ? 1 : 0));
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
                case DECIMAL, STRING -> WireFormat.WIRETYPE_LENGTH_DELIMITED;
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
            };
        }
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
