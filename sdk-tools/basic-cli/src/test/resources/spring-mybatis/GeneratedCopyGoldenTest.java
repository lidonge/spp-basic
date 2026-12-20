import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Golden test (D-NGR-NOGENERIC): for every generated model of this project, random instances copied by the generated
 * SppParticipants.hydrateCopy equal the former reflective copy (kept here as the reference), with the same aliasing,
 * into a fresh target and into a reused one.
 */
class GeneratedCopyGoldenTest {
    private Class<?> copyable;
    private Class<?> openEnum;
    private Method hydrateCopy;

    private List<Class<?>> models() throws Exception {
        var root = Path.of("target/classes");
        var names = new ArrayList<String>();
        try (var walk = Files.walk(root)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".class") && !p.toString().contains("$")).toList())
                names.add(root.relativize(file).toString().replace('/', '.').replaceAll("\\.class$", ""));
        }
        var models = new ArrayList<Class<?>>();
        for (String name : names) {
            if (name.endsWith(".SppParticipants")) {
                var participants = Class.forName(name, false, getClass().getClassLoader());
                copyable = Class.forName(name + "$Copyable", false, getClass().getClassLoader());
                openEnum = Class.forName(name + "$OpenEnum", false, getClass().getClassLoader());
                hydrateCopy = participants.getMethod("hydrateCopy", Object.class, Object.class);
            }
        }
        assertTrue(copyable != null, "SppParticipants generated");
        for (String name : names) {
            Class<?> type;
            try { type = Class.forName(name, false, getClass().getClassLoader()); } catch (Throwable e) { continue; }
            if (copyable.isAssignableFrom(type) && !type.isInterface()) models.add(type);
        }
        return models;
    }

    @Test void generatedCopiesEqualTheReflectiveCopy() throws Exception {
        var models = models();
        assertFalse(models.isEmpty());
        int checked = 0;
        for (var type : models) {
            for (int seed = 0; seed < 25; seed++) {
                Object source = instance(type, new Random(seed * 31L + type.getName().hashCode()), 0, new ArrayList<>());
                Object expected = reference(null, source, new IdentityHashMap<>());
                Object actual = hydrateCopy.invoke(null, null, source);
                same(type.getName() + " seed " + seed + " fresh", expected, actual);
                independent(source, actual);
                long targetSeed = seed * 17L + 5;
                Object refTarget = instance(type, new Random(targetSeed), 0, new ArrayList<>());
                Object genTarget = instance(type, new Random(targetSeed), 0, new ArrayList<>());
                Object e2 = reference(refTarget, source, new IdentityHashMap<>());
                Object a2 = hydrateCopy.invoke(null, genTarget, source);
                same(type.getName() + " seed " + seed + " reused", e2, a2);
                same(type.getName() + " seed " + seed + " reused target state", refTarget, genTarget);
                assertTrue((e2 == refTarget) == (a2 == genTarget), "target reuse");
                checked++;
            }
        }
        System.out.println("GOLDEN-COPY models=" + models.size() + " cases=" + checked);
    }

    // ---- the former reflective copy (SppParticipants before generated copies) ----
    private Object reference(Object target, Object source, IdentityHashMap<Object, Object> copies) {
        if (source == null || source == target || source instanceof Enum<?> || openEnum.isInstance(source)) return source;
        Object seen = copies.get(source);
        if (seen != null) return seen;
        if (source instanceof List<?> list) {
            @SuppressWarnings("unchecked")
            List<Object> values = target instanceof List<?> l ? (List<Object>) l : new ArrayList<>();
            copies.put(source, values);
            var next = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) next.add(reference(i < values.size() ? values.get(i) : null, list.get(i), copies));
            values.clear();
            values.addAll(next);
            return values;
        }
        Class<?> type = source.getClass();
        if (type.isArray()) {
            int size = java.lang.reflect.Array.getLength(source);
            Object values = java.lang.reflect.Array.newInstance(type.getComponentType(), size);
            copies.put(source, values);
            for (int i = 0; i < size; i++) java.lang.reflect.Array.set(values, i, reference(null, java.lang.reflect.Array.get(source, i), copies));
            return values;
        }
        if (type.getName().startsWith("java.")) return source;
        if (target == null || target.getClass() != type) target = BeanUtils.instantiateClass(type);
        copies.put(source, target);
        var in = new BeanWrapperImpl(source);
        var out = new BeanWrapperImpl(target);
        for (var property : out.getPropertyDescriptors()) {
            String name = property.getName();
            if (!"sppRevision".equals(name) && property.getReadMethod() != null && property.getWriteMethod() != null)
                out.setPropertyValue(name, reference(out.getPropertyValue(name), in.getPropertyValue(name), copies));
        }
        return target;
    }

    // ---- random instances (shared references on purpose) ----
    private Object instance(Class<?> type, Random random, int depth, List<Object> pool) throws Exception {
        Object value = type.getDeclaredConstructor().newInstance();
        pool.add(value);
        for (Field field : fields(type)) {
            field.setAccessible(true);
            Object v = value(field.getType(), field.getGenericType() instanceof ParameterizedType p ? p.getActualTypeArguments()[0] : null,
                    random, depth, pool);
            if (v != null || !field.getType().isPrimitive()) field.set(value, v);
        }
        return value;
    }

    private Object value(Class<?> type, java.lang.reflect.Type element, Random random, int depth, List<Object> pool) throws Exception {
        if (random.nextInt(7) == 0 && !type.isPrimitive()) return null;
        if (type == String.class) return random.nextBoolean() ? "s" + random.nextInt(100) : "q\"\\\n" + random.nextInt(9);
        if (type == BigDecimal.class) return BigDecimal.valueOf(random.nextLong() % 100000, random.nextInt(6));
        if (type == Long.class || type == long.class) return random.nextLong();
        if (type == Integer.class || type == int.class) return random.nextInt();
        if (type == Boolean.class || type == boolean.class) return random.nextBoolean();
        if (type == Double.class || type == double.class) return random.nextDouble();
        if (type == LocalDate.class) return LocalDate.of(2026, 1 + random.nextInt(12), 1 + random.nextInt(28));
        if (type.isEnum()) { var all = type.getEnumConstants(); return all[random.nextInt(all.length)]; }
        if (type == String[].class) return new String[] {"a" + random.nextInt(9), null};
        if (type == long[].class) return new long[] {random.nextLong(), 3};
        if (List.class.isAssignableFrom(type)) {
            var list = new ArrayList<Object>();
            int size = depth > 2 ? 0 : random.nextInt(4);
            for (int i = 0; i < size; i++) {
                if (element instanceof Class<?> c) list.add(element(c, random, depth, pool));
                else list.add(null);
            }
            return list;
        }
        if (copyable.isAssignableFrom(type)) {
            if (depth > 2) return null;
            for (Object prior : pool) if (prior.getClass() == type && random.nextInt(3) == 0) return prior;
            return instance(type, random, depth + 1, pool);
        }
        return null;
    }

    private Object element(Class<?> c, Random random, int depth, List<Object> pool) throws Exception {
        Object v = value(c, null, random, depth + 1, pool);
        return v;
    }

    private static List<Field> fields(Class<?> type) {
        var fields = new ArrayList<Field>();
        for (Field field : type.getDeclaredFields()) if (!Modifier.isStatic(field.getModifiers())) fields.add(field);
        return fields;
    }

    // ---- deep comparison with aliasing ----
    private void same(String where, Object expected, Object actual) throws Exception {
        compare(where, expected, actual, new IdentityHashMap<>(), new IdentityHashMap<>());
    }

    private void compare(String where, Object e, Object a, IdentityHashMap<Object, Object> ea, IdentityHashMap<Object, Object> ae) throws Exception {
        if (e == null || a == null) { assertTrue(e == a, where + ": " + e + " vs " + a); return; }
        assertEquals(e.getClass(), a.getClass(), where);
        boolean leaf = e.getClass().getName().startsWith("java.") && !(e instanceof List<?>) || e instanceof Enum<?> || openEnum.isInstance(e);
        if (leaf) { assertEquals(e, a, where); return; }
        if (ea.containsKey(e) || ae.containsKey(a)) {
            assertTrue(ea.get(e) == a && ae.get(a) == e, where + ": aliasing differs");
            return;
        }
        ea.put(e, a); ae.put(a, e);
        if (e instanceof List<?> el) {
            var al = (List<?>) a;
            assertEquals(el.size(), al.size(), where);
            for (int i = 0; i < el.size(); i++) compare(where + "[" + i + "]", el.get(i), al.get(i), ea, ae);
            return;
        }
        if (e.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(e);
            assertEquals(n, java.lang.reflect.Array.getLength(a), where);
            for (int i = 0; i < n; i++) compare(where + "[" + i + "]", java.lang.reflect.Array.get(e, i), java.lang.reflect.Array.get(a, i), ea, ae);
            return;
        }
        for (Field field : fields(e.getClass())) {
            field.setAccessible(true);
            compare(where + "." + field.getName(), field.get(e), field.get(a), ea, ae);
        }
    }

    private void independent(Object source, Object copy) throws Exception {
        walk(source, new IdentityHashMap<>(), copy, new IdentityHashMap<>());
    }

    private void walk(Object s, IdentityHashMap<Object, Boolean> seen, Object c, IdentityHashMap<Object, Boolean> unused) throws Exception {
        if (s == null || c == null || seen.containsKey(s)) return;
        boolean mutable = s instanceof List<?> || s.getClass().isArray() || copyable.isInstance(s);
        if (!mutable) return;
        if (s == c) fail("copy shares a mutable object with the source: " + s.getClass().getName());
        seen.put(s, true);
        if (s instanceof List<?> sl && c instanceof List<?> cl) {
            for (int i = 0; i < Math.min(sl.size(), cl.size()); i++) walk(sl.get(i), seen, cl.get(i), unused);
        } else if (copyable.isInstance(s) && s.getClass() == c.getClass()) {
            for (Field field : fields(s.getClass())) { field.setAccessible(true); walk(field.get(s), seen, field.get(c), unused); }
        }
    }
}
