package com.servpp.service.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.beans.IntrospectionException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Structural deep copy of plain generated model beans with the same result as the Jackson round trip of
 * {@link ParticipantCopies}, without building and parsing a token stream.
 * <p>
 * It applies only to classes whose Jackson view is exactly their bean properties: a public no-argument constructor, every
 * readable property also writable with the same type, no public fields, no Jackson annotation but a plain
 * {@code @JsonProperty}, and property types that a round trip returns unchanged (strings, boxed numbers, big decimals,
 * enums, and lists, string-keyed maps and nested such beans of the declared class). Anything else, or a value whose runtime
 * class is not the declared one, makes {@link #copy} return {@code null} and the caller uses Jackson as before.
 * {@code -Dspp.copy.verify=true} runs both and fails on any difference.
 */
final class FastBeanCopy {
    private static final class Fallback extends RuntimeException {
        Fallback() { super(null, null, false, false); }
    }
    private static final Fallback FALLBACK = new Fallback();
    private static final int MAX_DEPTH = 48;

    private record Prop(FastAccess.Getter getter, FastAccess.Setter setter, Class<?> raw, Type generic) { }
    private record Plan(Constructor<?> constructor, Prop[] props) { }
    private static final Object INELIGIBLE = new Object();

    private static final ClassValue<Object> PLANS = new ClassValue<>() {
        @Override protected Object computeValue(Class<?> type) {
            try {
                Plan plan = plan(type);
                return plan == null ? INELIGIBLE : plan;
            } catch (IntrospectionException | ReflectiveOperationException | RuntimeException failure) {
                return INELIGIBLE;
            }
        }
    };

    /** Off switch for diagnosis only; the result is the same either way. */
    static final boolean ENABLED = !Boolean.getBoolean("spp.copy.fast.off");
    /** Runs the Jackson round trip too and fails when the two copies differ (used by the test suites). */
    static final boolean VERIFY = Boolean.getBoolean("spp.copy.verify");

    private FastBeanCopy() { }

    /** A deep copy of {@code value}, or {@code null} when Jackson has to do it. */
    static Object copy(Object value) {
        if (!(PLANS.get(value.getClass()) instanceof Plan)) return null;
        try {
            return copyBean(value, 0);
        } catch (Fallback fallback) {
            return null;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
    }

    private static Plan plan(Class<?> type) throws IntrospectionException, ReflectiveOperationException {
        if (type.isInterface() || type.isEnum() || type.isArray() || type.isPrimitive() || type.isRecord()
                || Modifier.isAbstract(type.getModifiers()) || type.getEnclosingClass() != null && !Modifier.isStatic(type.getModifiers())
                || !Modifier.isPublic(type.getModifiers()) || type.getName().startsWith("java.")) return null;
        for (Annotation annotation : type.getAnnotations())
            if (annotation.annotationType().getName().startsWith("com.fasterxml.jackson")) return null;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (Modifier.isPublic(field.getModifiers())) return null;
                for (Annotation annotation : field.getAnnotations())
                    if (annotation.annotationType().getName().startsWith("com.fasterxml.jackson")) return null;
            }
        }
        for (Constructor<?> candidate : type.getDeclaredConstructors())
            for (Annotation annotation : candidate.getAnnotations())
                if (annotation.annotationType().getName().startsWith("com.fasterxml.jackson")) return null;
        for (Method method : type.getMethods()) {
            if (method.getDeclaringClass() == Object.class) continue;
            for (Annotation annotation : method.getAnnotations())
                if (annotation.annotationType().getName().startsWith("com.fasterxml.jackson")
                        && !(annotation instanceof JsonProperty)) return null;
        }
        Constructor<?> constructor = type.getConstructor();
        List<Prop> props = new ArrayList<>();
        for (var property : BeanProperties.of(type)) {
            Method getter = property.getReadMethod();
            if (getter == null) continue;
            Method setter = property.getWriteMethod();
            if (setter == null || setter.getParameterCount() != 1 || setter.getParameterTypes()[0] != getter.getReturnType()
                    || Modifier.isStatic(getter.getModifiers()) || Modifier.isStatic(setter.getModifiers())) return null;
            if (!plainJackson(getter) || !plainJackson(setter)) return null;
            if (!supported(getter.getGenericReturnType())) return null;
            getter.setAccessible(true);
            setter.setAccessible(true);
            props.add(new Prop(FastAccess.getter(getter), FastAccess.setter(setter), getter.getReturnType(), getter.getGenericReturnType()));
        }
        // any other public no-argument "getX" that Jackson would see as a property but BeanProperties does not
        return new Plan(constructor, props.toArray(Prop[]::new));
    }

    private static boolean plainJackson(Method method) {
        for (Annotation annotation : method.getAnnotations()) {
            String name = annotation.annotationType().getName();
            if (!name.startsWith("com.fasterxml.jackson")) continue;
            if (!(annotation instanceof JsonProperty property)) return false;
            if (property.access() != JsonProperty.Access.AUTO || property.required() || !property.defaultValue().isEmpty()
                    || property.index() != JsonProperty.INDEX_UNKNOWN) return false;
        }
        return true;
    }

    private static boolean leaf(Class<?> type) {
        return type == String.class || type == Boolean.class || type == Integer.class || type == Long.class
                || type == Short.class || type == Byte.class || type == BigDecimal.class || type == BigInteger.class
                || type == Double.class || type.isPrimitive() && type != char.class && type != float.class
                || type.isEnum();
    }

    /** Static shape check of a property type; nested bean classes are checked when met. */
    private static boolean supported(Type type) {
        if (type instanceof Class<?> raw) {
            if (leaf(raw)) return true;
            return !raw.isInterface() && !raw.isArray() && !raw.getName().startsWith("java.") && raw != Object.class;
        }
        if (type instanceof ParameterizedType parameterized) {
            Class<?> raw = (Class<?>) parameterized.getRawType();
            Type[] arguments = parameterized.getActualTypeArguments();
            if (raw == List.class) return element(arguments[0]);
            if (raw == Map.class) return arguments[0] == String.class && element(arguments[1]);
        }
        return false;
    }

    private static boolean element(Type type) {
        if (type instanceof java.lang.reflect.WildcardType || type instanceof java.lang.reflect.TypeVariable<?>
                || type instanceof GenericArrayType) return false;
        return supported(type);
    }

    private static Object copyBean(Object value, int depth) throws ReflectiveOperationException {
        if (depth > MAX_DEPTH) throw FALLBACK;
        if (!(PLANS.get(value.getClass()) instanceof Plan plan)) throw FALLBACK;
        Object result = plan.constructor().newInstance();
        for (Prop prop : plan.props()) {
            Object item = prop.getter().get(value);
            prop.setter().set(result, item == null ? null : copyValue(item, prop.raw(), prop.generic(), depth + 1));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Object copyValue(Object value, Class<?> raw, Type generic, int depth) throws ReflectiveOperationException {
        if (leaf(raw)) return value;
        if (generic instanceof ParameterizedType parameterized) {
            Type[] arguments = parameterized.getActualTypeArguments();
            if (raw == List.class) {
                if (!(value instanceof List<?> list)) throw FALLBACK;
                List<Object> result = new ArrayList<>(list.size());
                for (Object item : list) result.add(item == null ? null : copyValue(item, rawOf(arguments[0]), arguments[0], depth + 1));
                return result;
            }
            if (raw == Map.class) {
                if (!(value instanceof Map<?, ?> map)) throw FALLBACK;
                Map<Object, Object> result = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    Object item = entry.getValue();
                    result.put(entry.getKey(), item == null ? null : copyValue(item, rawOf(arguments[1]), arguments[1], depth + 1));
                }
                return result;
            }
            throw FALLBACK;
        }
        if (value.getClass() != raw) throw FALLBACK;
        return copyBean(value, depth);
    }

    private static Class<?> rawOf(Type type) {
        if (type instanceof Class<?> raw) return raw;
        if (type instanceof ParameterizedType parameterized) return (Class<?>) parameterized.getRawType();
        throw FALLBACK;
    }
}
