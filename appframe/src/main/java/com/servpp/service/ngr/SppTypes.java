package com.servpp.service.ngr;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Objects;
import java.util.StringJoiner;

/** Generic parameter types written by generated code as constants (equal to, and named like, the JDK's own). */
public final class SppTypes {
    private SppTypes() { }

    /** {@code java.util.List<element>}. */
    public static ParameterizedType list(Type element) { return of(java.util.List.class, element); }

    public static ParameterizedType of(Class<?> raw, Type... arguments) { return new Parameterized(raw, arguments.clone()); }

    private record Parameterized(Class<?> raw, Type[] arguments) implements ParameterizedType {
        @Override public Type[] getActualTypeArguments() { return arguments.clone(); }
        @Override public Type getRawType() { return raw; }
        @Override public Type getOwnerType() { return raw.getDeclaringClass(); }
        @Override public String getTypeName() {
            var joiner = new StringJoiner(", ", raw.getName() + "<", ">");
            for (Type argument : arguments) joiner.add(argument.getTypeName());
            return joiner.toString();
        }
        @Override public String toString() { return getTypeName(); }
        @Override public boolean equals(Object other) {
            return other instanceof ParameterizedType that && raw.equals(that.getRawType())
                    && Objects.equals(getOwnerType(), that.getOwnerType())
                    && Arrays.equals(arguments, that.getActualTypeArguments());
        }
        @Override public int hashCode() { return Arrays.hashCode(arguments) ^ Objects.hashCode(getOwnerType()) ^ raw.hashCode(); }
    }
}
