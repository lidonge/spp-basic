package com.servpp.service.runtime;

import java.lang.invoke.CallSite;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Direct accessors for bean getters and setters that the runtime calls on every participant walk and copy. A call
 * through {@link Method#invoke} cannot be inlined; the accessor is a generated lambda that the JIT compiles to a plain
 * call. Behaviour is that of {@code Method.invoke}: a failure of the accessed method surfaces as
 * {@link InvocationTargetException}, and a method the lambda factory cannot reach (not public, other class loader,
 * not accessible) is served by the reflective {@code Method} itself.
 */
public final class FastAccess {
    private FastAccess() { }

    /** Whether a property getter or setter is called through generated lambdas; {@code -Dspp.access.reflective=true} turns it off. */
    private static final boolean ENABLED = !Boolean.getBoolean("spp.access.reflective");

    @FunctionalInterface
    public interface Getter { Object get(Object target) throws ReflectiveOperationException; }

    @FunctionalInterface
    public interface Setter { void set(Object target, Object value) throws ReflectiveOperationException; }

    /** Whether a class loaded elsewhere (another class loader) is the very class this loader resolves by name. */
    private static boolean visible(Class<?> type) {
        while (type.isArray()) type = type.getComponentType();
        if (type.isPrimitive()) return true;
        try {
            return Class.forName(type.getName(), false, FastAccess.class.getClassLoader()) == type;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    private static boolean visible(Method method) {
        if (!visible(method.getDeclaringClass()) || !visible(method.getReturnType())) return false;
        for (Class<?> parameter : method.getParameterTypes()) if (!visible(parameter)) return false;
        return true;
    }

    public static Getter getter(Method method) {
        if (ENABLED && visible(method) && Modifier.isPublic(method.getModifiers()) && Modifier.isPublic(method.getDeclaringClass().getModifiers())
                && !Modifier.isStatic(method.getModifiers()) && method.getParameterCount() == 0
                && method.getReturnType() != void.class) {
            try {
                Function<Object, Object> function = lambdaGetter(method);
                Class<?> owner = method.getDeclaringClass();
                return target -> {
                    if (target == null || !owner.isInstance(target)) return method.invoke(target);
                    try { return function.apply(target); }
                    catch (LinkageError unlinked) { return method.invoke(target); }
                    catch (Throwable failure) { throw new InvocationTargetException(failure); }
                };
            } catch (Throwable unavailable) { /* reflective below */ }
        }
        return target -> method.invoke(target);
    }

    public static Setter setter(Method method) {
        if (ENABLED && visible(method) && Modifier.isPublic(method.getModifiers()) && Modifier.isPublic(method.getDeclaringClass().getModifiers())
                && !Modifier.isStatic(method.getModifiers()) && method.getParameterCount() == 1) {
            try {
                BiConsumer<Object, Object> consumer = lambdaSetter(method);
                Class<?> owner = method.getDeclaringClass();
                Class<?> parameter = wrapper(method.getParameterTypes()[0]);
                boolean primitive = method.getParameterTypes()[0].isPrimitive();
                return (target, value) -> {
                    // anything the lambda cannot take as is (widening, null for a primitive, wrong class) is left to Method.invoke
                    if (target == null || !owner.isInstance(target) || (value == null ? primitive : !parameter.isInstance(value))) {
                        method.invoke(target, value);
                        return;
                    }
                    try { consumer.accept(target, value); }
                    catch (LinkageError unlinked) { method.invoke(target, value); }
                    catch (Throwable failure) { throw new InvocationTargetException(failure); }
                };
            } catch (Throwable unavailable) { /* reflective below */ }
        }
        return (target, value) -> method.invoke(target, value);
    }

    @SuppressWarnings("unchecked")
    private static Function<Object, Object> lambdaGetter(Method method) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        MethodHandle implementation = lookup.unreflect(method);
        CallSite site = LambdaMetafactory.metafactory(lookup, "apply", MethodType.methodType(Function.class),
                MethodType.methodType(Object.class, Object.class), implementation,
                MethodType.methodType(wrapper(method.getReturnType()), method.getDeclaringClass()));
        return (Function<Object, Object>) site.getTarget().invokeExact();
    }

    @SuppressWarnings("unchecked")
    private static BiConsumer<Object, Object> lambdaSetter(Method method) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        MethodHandle implementation = lookup.unreflect(method);
        CallSite site = LambdaMetafactory.metafactory(lookup, "accept", MethodType.methodType(BiConsumer.class),
                MethodType.methodType(void.class, Object.class, Object.class), implementation,
                MethodType.methodType(void.class, method.getDeclaringClass(), wrapper(method.getParameterTypes()[0])));
        return (BiConsumer<Object, Object>) site.getTarget().invokeExact();
    }

    private static Class<?> wrapper(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        return type;
    }
}
