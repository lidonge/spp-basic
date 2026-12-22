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
    /** What one audit pass saw: the cache entries compared and the entries that differ from the database. */
    public record Result(long entries, List<String> problems) { }

    /** Totals over the whole test run, printed once when the run ends (gate report line). */
    private static final class Totals implements ExtensionContext.Store.CloseableResource {
        final java.util.concurrent.atomic.AtomicLong entries = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicLong problems = new java.util.concurrent.atomic.AtomicLong();

        @Override public void close() {
            System.out.println("CACHE-AUDIT entries=" + entries.get() + " problems=" + problems.get());
        }
    }

    /** Loads every current entry of the read cache again (call outside a transaction) and compares it with the cached value. */
    public static Result run() {
        var problems = new ArrayList<String>();
        var entries = new java.util.concurrent.atomic.AtomicLong();
        SppReadCache.audit((table, key, cached, expected) -> {
            entries.incrementAndGet();
            try { compare(table + " " + key, cached, expected, 0); } catch (AssertionError e) { problems.add(e.getMessage()); } catch (Exception e) { problems.add(table + " " + key + ": " + e); }
        });
        return new Result(entries.get(), problems);
    }

    @Override public void afterTestExecution(ExtensionContext context) {
        var result = run();
        var totals = context.getRoot().getStore(ExtensionContext.Namespace.create(SppCacheAudit.class))
                .getOrComputeIfAbsent(Totals.class, key -> new Totals(), Totals.class);
        totals.entries.addAndGet(result.entries());
        totals.problems.addAndGet(result.problems().size());
        failIfAny(result, context.getDisplayName());
    }

    /** A stale entry fails the test: the message names the table and the primary key of every entry that differs. */
    public static void failIfAny(Result result, String where) {
        if (!result.problems().isEmpty()) throw new AssertionError("read cache audit after " + where + ": " + result.problems());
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
