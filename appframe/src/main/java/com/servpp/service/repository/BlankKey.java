package com.servpp.service.repository;

import com.servpp.service.runtime.BlankStrings;

/**
 * A String key part that APP declares blankable ({@code blank X.f { ...; key; }}). A value that the policy reads
 * as blank is a valid key value; reads and writes use its canonical form, so every blank spelling addresses the
 * same row.
 *
 * <p>Encoding in an object id: a single key part is its canonical string, a composite id carries it as an empty
 * base64 segment (or the base64 of the padding for the spaces form), see {@link CompositeObjectId}. The canonical
 * form is never null, because a physical primary key and an object id cannot hold null.
 */
public record BlankKey(boolean readsNull, boolean readsEmpty, boolean readsSpaces, String canonical) {
    public BlankKey {
        if (canonical == null) throw new IllegalArgumentException("A blankable key part needs a non-null canonical form.");
    }

    /** Whether the value is a blank spelling the policy accepts. */
    public boolean matches(Object value) {
        if (value == null) return readsNull;
        return value instanceof CharSequence text && BlankStrings.matches(text.toString(), readsNull, readsEmpty, readsSpaces);
    }

    /** The canonical form of a blank value; any other value is returned unchanged. */
    public Object canonicalize(Object value) {
        return matches(value) ? canonical : value;
    }
}
