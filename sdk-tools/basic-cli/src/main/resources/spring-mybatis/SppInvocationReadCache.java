import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Ordinary row images used only by the current scenario and its in-process calls. */
public final class SppInvocationReadCache {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();

    private SppInvocationReadCache() { }

    public static final class Scope implements AutoCloseable, TransactionSynchronization {
        private final Map<String, Map<List<Object>, Object>> tables = new HashMap<>();

        private Scope() { }

        @Override public void close() {
            CURRENT.remove();
            tables.clear();
        }

        @Override public void savepointRollback(Object savepoint) {
            tables.clear();
        }

        @Override public void afterCompletion(int status) {
            if (status != STATUS_COMMITTED) tables.clear();
        }
    }

    public static Scope open() {
        if (CURRENT.get() != null) return null;
        var scope = new Scope();
        CURRENT.set(scope);
        track(scope);
        return scope;
    }

    static void trackTransaction() {
        var scope = CURRENT.get();
        if (scope != null) track(scope);
    }

    private static void track(Scope scope) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && !TransactionSynchronizationManager.getSynchronizations().contains(scope))
            TransactionSynchronizationManager.registerSynchronization(scope);
    }

    private static <T> T readImage(String table, List<Object> key, Supplier<T> load,
                                   UnaryOperator<T> ordinary, UnaryOperator<T> refresh) {
        var scope = CURRENT.get();
        if (scope == null) return load.get();
        track(scope);
        var rows = scope.tables.computeIfAbsent(table, ignored -> new HashMap<>());
        @SuppressWarnings("unchecked")
        T hit = (T) rows.get(key);
        if (hit != null) return refresh.apply(ordinary.apply(hit));
        T row = load.get();
        if (row != null) rows.put(key, ordinary.apply(row));
        return row;
    }

    public static <T> T read(String table, List<Object> key, Supplier<T> load,
                             UnaryOperator<T> ordinary, UnaryOperator<T> refresh) {
        return readImage(table, key, load, ordinary, refresh);
    }

    public static <T> List<T> readList(String table, List<Object> key, Supplier<List<T>> load,
                                       UnaryOperator<T> ordinary, UnaryOperator<List<T>> refresh) {
        return readImage(table, key, load, rows -> rows.stream().map(ordinary).toList(), refresh);
    }

    public static void written(String table) {
        var scope = CURRENT.get();
        if (scope == null) return;
        track(scope);
        scope.tables.remove(table);
    }
}
