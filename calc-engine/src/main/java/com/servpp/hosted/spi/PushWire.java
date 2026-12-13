package com.servpp.hosted.spi;

import java.util.List;

/**
 * Host callbacks of a compiler-generated wire decoder (A-416). The compiler emits one straight-line decoder per pushed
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

    static IllegalArgumentException invalid() { return new IllegalArgumentException("PUSH_ENCODING_INVALID"); }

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
