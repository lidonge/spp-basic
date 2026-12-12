package com.servpp.service.repository;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * Pure value functions the emitted query binders of generated services call (NGR S3): the argument a key term reads,
 * a membership list and the blank rule of one value. The binder itself (which term reads what, in which order, with
 * which rewrite) is generated code.
 */
public final class QueryBinding {
    private QueryBinding() { }

    /** The argument at {@code index}, or null when the call carries none. */
    public static Object source(Object[] args, int index) {
        return args == null || index < 0 || index >= args.length ? null : args[index];
    }

    /** The storage identity of a participant (key path {@code @storageIdentity}). */
    public static Object identity(Object source) {
        return RepositoryParticipantSnapshots.objectIdentity(source, source.getClass().getSimpleName()).orElse(null);
    }

    /** The values of a membership argument: a blank spelling is its canonical form, null and unusable blanks drop out. */
    public static List<Object> membership(Object source, BlankKey blankKey) {
        if (source == null) return List.of();
        var values = new LinkedHashSet<Object>();
        if (source instanceof Iterable<?> collection) {
            for (Object value : collection) values.add(value(value, blankKey, false));
        } else if (source instanceof Object[] array) {
            for (Object value : array) values.add(value(value, blankKey, false));
        } else {
            throw new IllegalArgumentException("QUERY_IN_ARGUMENT");
        }
        values.remove(null);
        return List.copyOf(values);
    }

    /** One bound value: a blankable key's blank spelling is its canonical form; other blank text is a missing value (null). */
    public static Object value(Object value, BlankKey blankKey, boolean explicitBlank) {
        if (blankKey != null && blankKey.matches(value)) return blankKey.canonical();
        return value instanceof CharSequence text && text.toString().isBlank() && !explicitBlank ? null : value;
    }

    /** True when the participant's path carries a deliberately bound blank. */
    public static boolean explicitBlank(Object source, String path) {
        return BlankReadKeys.contains(source, path);
    }
}
