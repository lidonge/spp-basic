package com.servpp.service.numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * The default of a numeric fact that has no value is zero (like an unset boolean is false, and a null fact counts
 * as 0 in a sum), and a nested participant list that is absent is an empty list. It is applied where a participant comes into being: when a request is read and when a stored
 * row is loaded, so a field added to an entity after requests were written or rows were stored reads as 0.
 */
public final class NumericDefaults {
    private NumericDefaults() { }

    private record Slot(String property, java.util.function.Supplier<Object> zero) { }

    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, List<Slot>> SLOTS = new java.util.concurrent.ConcurrentHashMap<>();

    private static List<Slot> slots(com.servpp.service.ngr.SppModel model) {
        return SLOTS.computeIfAbsent(model.getClass(), type -> {
            var slots = new ArrayList<Slot>();
            // Generated participants live in a "model" package; other beans are left as they are.
            if (!type.getPackageName().endsWith(".model")) return List.of();
            for (String property : model.sppProperties()) {
                Class<?> propertyType = model.sppType(property);
                Object zero = zero(propertyType);
                // A list-valued fact (a nested participant collection) that is absent is an empty list, never null.
                boolean list = propertyType == List.class;
                if (zero == null && !list) continue;
                slots.add(new Slot(property, list ? ArrayList::new : () -> zero));
            }
            return List.copyOf(slots);
        });
    }

    /** Zero of a boxed numeric type, or null for any other type (including primitives, which are never null). */
    public static Object zero(Class<?> type) {
        if (type == Long.class) return 0L;
        if (type == Integer.class) return 0;
        if (type == Short.class) return (short) 0;
        if (type == Byte.class) return (byte) 0;
        if (type == Double.class) return 0.0d;
        if (type == Float.class) return 0.0f;
        if (type == BigDecimal.class) return BigDecimal.ZERO;
        if (type == BigInteger.class) return BigInteger.ZERO;
        return null;
    }

    /** Sets every numeric fact of a generated participant that has no value to zero, and every absent list to an empty list. */
    public static <T> T fill(T participant) {
        if (participant instanceof com.servpp.service.ngr.SppModel model)
            for (Slot slot : slots(model))
                if (model.sppGet(slot.property()) == null) model.sppSet(slot.property(), slot.zero().get());
        return participant;
    }
}
