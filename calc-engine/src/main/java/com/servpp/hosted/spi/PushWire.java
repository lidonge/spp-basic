package com.servpp.hosted.spi;

import java.util.List;

/**
 * Host callbacks of a compiler-generated wire decoder. The compiler emits one straight-line decoder per pushed
 * service of a binary push group: every field in its fixed order, typed reads at running offsets, no per-field
 * dispatch and no runtime decode plan. Only the values that need host state (string caches, provisioned keys) and
 * decimals that are not held as words come here, each from a fixed place in the generated code.
 *
 * <p>The wire format is {@link PushEncoding.Binary}; the generated decoder accepts and rejects exactly what its
 * decoder does and yields the same values.
 */
public interface PushWire {
    /** Lane form: an int input held in words[2i] (the value slot holds this mark). */
    Object INT = new Object() { @Override public String toString() { return "INT"; } };
    /** Lane form: a long input held in words[2i]. */
    Object LONG = new Object() { @Override public String toString() { return "LONG"; } };

    /** A present string of a keyed input (keyOf): size bytes at p[at], within the payload; maxLength is its declared length. */
    Object key(int input, byte[] p, int at, int size, int maxLength);

    /** An absent keyed input (a nullable key). */
    default void absentKey(int input) { }

    /** Any other present string. */
    Object text(int input, byte[] p, int at, int size, int maxLength);

    /** A present decimal that is not held as a word: wider than 38 digits or outside its declared range. */
    Object decimal(int input, byte[] p, int at, PushDecimal type);

    /** A narrow decimal held in words[2i] / words[2i+1] ({@link PushEncoding#WORD}). */
    Object WORD = PushEncoding.WORD;

    static IllegalArgumentException invalid() { return new IllegalArgumentException("PUSH_ENCODING_INVALID"); }

    /**
     * A present string field of an array element: size bytes at p[at], within the payload; maxLength is its declared
     * length. No host callback and no cache (an element is a per-call value). Accepts and rejects exactly as the
     * Binary decoder does for any string: ASCII longer than maxLength is invalid; anything else must be well-formed
     * UTF-8 of at most maxLength code points.
     */
    static String elementText(byte[] p, int at, int size, int maxLength) {
        boolean ascii = true;
        for (int k = 0; k < size && ascii; k++) ascii = p[at + k] >= 0;
        if (ascii) {
            if (size > maxLength) throw invalid();
            return new String(p, at, size, java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        String text;
        try {
            text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(p, at, size)).toString();
        } catch (java.nio.charset.CharacterCodingException malformed) {
            throw invalid();
        }
        if (text.codePointCount(0, text.length()) > maxLength) throw invalid();
        return text;
    }

    /** Big-endian int at p[at] (the caller checked the bounds); the hosted bytecode policy admits no VarHandle. */
    static int i32(byte[] p, int at) { return (int) I32.get(p, at); }

    /** Big-endian long at p[at] (the caller checked the bounds). */
    static long i64(byte[] p, int at) { return (long) I64.get(p, at); }

    java.lang.invoke.VarHandle I32 =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(int[].class, java.nio.ByteOrder.BIG_ENDIAN);
    java.lang.invoke.VarHandle I64 =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.BIG_ENDIAN);

    /** The values {@link PushEncoding.Binary#decodeVector} gives for strings and decimals, for one service schema. */
    final class Vector implements PushWire {
        private final List<PushEncoding.Field> schema;

        public Vector(List<PushEncoding.Field> schema) { this.schema = List.copyOf(schema); }

        @Override public Object key(int input, byte[] p, int at, int size, int maxLength) {
            return PushEncoding.Binary.text(schema.get(input), p, at, size);
        }

        @Override public Object text(int input, byte[] p, int at, int size, int maxLength) {
            return PushEncoding.Binary.text(schema.get(input), p, at, size);
        }

        @Override public Object decimal(int input, byte[] p, int at, PushDecimal type) { return type.read(p, at); }
    }
}
