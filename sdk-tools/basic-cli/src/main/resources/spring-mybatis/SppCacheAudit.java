import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Cache audit (gate G1), test scope only: right after every test method, before its cleanup, every entry of the shared read cache
 * ({@link SppReadCache}) is loaded again and compared value by value (BigDecimal with scale) with what a fresh load stores.
 * A stale entry fails the test. Emitted only into projects that use readCache; a test that never filled the cache audits nothing.
 */
public class SppCacheAudit implements AfterTestExecutionCallback {
    private static final java.util.concurrent.atomic.AtomicLong ENTRIES = new java.util.concurrent.atomic.AtomicLong();

    @Override public void afterTestExecution(ExtensionContext context) {
        var problems = new ArrayList<String>();
        SppReadCache.audit((table, key, cached, expected) -> {
            ENTRIES.incrementAndGet();
            try { compare(table + " " + key, cached, expected, 0); } catch (AssertionError e) { problems.add(e.getMessage()); } catch (Exception e) { problems.add(table + " " + key + ": " + e); }
        });
        if (System.getProperty("spp.cacheAudit.report") != null)
            System.out.println("CACHE-AUDIT entries=" + ENTRIES.get() + " problems=" + problems.size());
        if (!problems.isEmpty()) throw new AssertionError("read cache audit after " + context.getDisplayName() + ": " + problems);
    }

    private static void compare(String where, Object cached, Object expected, int depth) throws Exception {
        if (cached == null || expected == null) {
            if (cached != expected) throw new AssertionError(where + ": cached " + cached + " vs database " + expected);
            return;
        }
        if (cached instanceof List<?> && !(expected instanceof List<?>) || cached.getClass() != expected.getClass() && !(cached instanceof List<?>))
            throw new AssertionError(where + ": " + cached.getClass() + " vs " + expected.getClass());
        if (cached instanceof BigDecimal a) {
            if (!a.equals(expected)) throw new AssertionError(where + ": " + a + " vs " + expected);
            return;
        }
        if (cached instanceof List<?> a) {
            var b = (List<?>) expected;
            if (a.size() != b.size()) throw new AssertionError(where + ": size " + a.size() + " vs " + b.size());
            for (int i = 0; i < a.size(); i++) compare(where + "[" + i + "]", a.get(i), b.get(i), depth + 1);
            return;
        }
        if (cached.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(cached);
            if (n != java.lang.reflect.Array.getLength(expected)) throw new AssertionError(where + ": array length");
            for (int i = 0; i < n; i++) compare(where + "[" + i + "]", java.lang.reflect.Array.get(cached, i), java.lang.reflect.Array.get(expected, i), depth + 1);
            return;
        }
        if (cached.getClass().getName().startsWith("java.") || cached instanceof Enum<?> || depth > 8) {
            if (!cached.equals(expected)) throw new AssertionError(where + ": " + cached + " vs " + expected);
            return;
        }
        if (cached.getClass().isRecord()) {
            for (var component : cached.getClass().getRecordComponents()) {
                var accessor = component.getAccessor();
                accessor.setAccessible(true);
                compare(where + "." + component.getName(), accessor.invoke(cached), accessor.invoke(expected), depth + 1);
            }
            return;
        }
        boolean any = false;
        for (Class<?> type = cached.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                any = true;
                compare(where + "." + field.getName(), field.get(cached), field.get(expected), depth + 1);
            }
        }
        if (!any && !cached.equals(expected)) throw new AssertionError(where + ": " + cached + " vs " + expected);
    }
}
