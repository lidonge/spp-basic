import java.util.*;
import java.util.function.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** A lazy view of one participant's links. The transaction owns both links and member rows. */
public final class SppMembers<T> extends AbstractList<T> {
    private final JdbcTemplate jdbc;
    private final String links;
    /** The owner as given (its key, or the key with its book ordinal); its text form is taken when first needed. */
    private final Object ownerRef;
    private String owner;
    private final List<String> references;
    private final Function<T, Object> key, order;
    private final Function<String,T> read;
    private final Consumer<T> insert, delete;
    private final UnaryOperator<T> image;
    /** The invocation's unit of work: the baseline of each member row read or written lives there (L-1223-member-writeback). */
    private final UnitOfWork work;
    private final Map<String,T> loaded = new LinkedHashMap<>();
    private final UnaryOperator<List<T>> materialize;
    private List<T> rows;

    /**
     * The functions of one member collection of a store: built once with the store (they reach the mappers through
     * it), so a read only binds them to its owner (D-NGR-NOGENERIC: no per-read construction of the collection's code).
     */
    public record Shape<T>(String links, List<String> references, Function<T,Object> key, Function<T,Object> order,
                           Function<String,T> read, Consumer<T> insert, Consumer<T> delete,
                           UnaryOperator<List<T>> materialize, UnaryOperator<T> image) { }

    public SppMembers(JdbcTemplate jdbc, String links, Object owner, List<String> references, Function<T,Object> key,
                      Function<T,Object> order, Function<String,T> read, Consumer<T> insert, Consumer<T> delete,
                      UnaryOperator<List<T>> materialize, UnaryOperator<T> image, UnitOfWork work) {
        this(jdbc, new Shape<>(links, references, key, order, read, insert, delete, materialize, image), owner, work);
    }

    /** {@code image}: the generated independent copy of a member row (its deep copy with the stored revision). */
    public SppMembers(JdbcTemplate jdbc, Shape<T> shape, Object owner, UnitOfWork work) {
        String links = shape.links();
        Function<T,Object> key = shape.key(), order = shape.order();
        UnaryOperator<List<T>> materialize = shape.materialize();
        this.materialize = materialize;
        this.jdbc = jdbc;
        this.links = links;
        this.ownerRef = Objects.requireNonNull(owner);
        this.references = shape.references();
        this.key = key;
        this.order = order;
        this.read = shape.read();
        this.insert = shape.insert();
        this.delete = shape.delete();
        this.image = shape.image();
        this.work = work;
    }

    private String owner() {
        if (owner == null) owner = ownerRef.toString();
        return owner;
    }

    private T load(String id) {
        return loaded.computeIfAbsent(id, k -> {
            T value = read.apply(k);
            remember(value, value);
            return value;
        });
    }

    /** The baseline of {@code member}: an independent image of the row {@code stored} as read or inserted, once per member. */
    private void remember(T member, T stored) {
        if (work != null && member != null && stored != null && work.baseline(member) == null) work.remember(member, image.apply(stored));
    }

    /**
     * L-1223-member-writeback: called by the owner's generated built-in update right after the owner row is written.
     * {@code write} is the generated write of one member: it compares the member with its baseline over the ordinary
     * columns, returns false for an unchanged one (no statement), else checks and writes it as an ordinary update of the
     * member table and advances the baseline. Only the members this view loaded are candidates; a removed one is not.
     * A member whose key no longer names its row is refused (A-1223-mwb Q1). The database rollback undoes a write; the
     * view then reads its members again, and the unit of work's checkpoint restores the baselines (S9).
     */
    public static <T> void writeBack(List<T> list, Predicate<T> write) {
        if (list instanceof SppMembers<T> members) members.writeBack(write);
    }

    private void writeBack(Predicate<T> write) {
        boolean written = false;
        for (var entry : List.copyOf(loaded.entrySet())) {
            T member = entry.getValue();
            if (member == null) continue;
            if (!entry.getKey().equals(String.valueOf(key.apply(member)))) throw BusinessException.executionFailure("MEMBER_KEY_CHANGED");
            written |= write.test(member);
        }
        if (written) TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) { loaded.clear(); rows = null; }
            }
        });
    }

    public static <T> T findByKey(List<T> list, Object key, Function<T, Object> keyOf) {
        if (list instanceof SppMembers<T> members) return members.lookup(key);
        return list == null ? null : list.stream().filter(t -> equalKey(keyOf.apply(t), key)).findFirst().orElse(null);
    }

    private static boolean equalKey(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y)
            return new java.math.BigDecimal(x.toString()).compareTo(new java.math.BigDecimal(y.toString())) == 0;
        return Objects.equals(a, b);
    }

    private T lookup(Object key) {
        if (key == null) return null;
        String id = key.toString();
        if (loaded.containsKey(id)) return loaded.get(id);
        return jdbc.queryForList("SELECT member_key FROM " + links + " WHERE owner_key=? AND member_key=?",
                String.class, owner(), id).isEmpty() ? null : load(id);
    }

    private List<T> rows() {
        if (rows == null) rows = materialize.apply(jdbc.queryForList("SELECT member_key FROM " + links
                + " WHERE owner_key=? ORDER BY sort_key, ordinal", String.class, owner()).stream().map(this::load).toList());
        return rows;
    }

    @Override public T get(int index) { return rows().get(index); }
    @Override public int size() { return rows().size(); }

    public static <T> void change(List<T> list, T value, boolean add, Predicate<T> removable) {
        if (!(list instanceof SppMembers<T> members) || !TransactionSynchronizationManager.isActualTransactionActive())
            throw new BusinessException("MEMBER_TRANSACTION_REQUIRED");
        members.change(value, add, removable);
    }

    /**
     * The built-in insert of an owner, right after its row: stores the members the request supplied inside the owner's
     * stored collection, each through {@link #change} with {@code add}, the path of {@code +=}. Returns the owner's stored
     * view, which the generated insert installs as the owner's collection, as after a read; a collection that is empty,
     * absent or already a stored view is returned as it is. A member without its key is refused as in {@code +=}; none is
     * numbered here (a {@code number(...)} rule is only accepted on a {@code +=} service).
     */
    public static <T> List<T> insertSupplied(List<T> supplied, SppMembers<T> view) {
        if (supplied == null || supplied.isEmpty() || supplied instanceof SppMembers) return supplied;
        for (T member : new ArrayList<>(supplied)) {
            if (member == null) continue;
            change(view, member, true, m -> true);
        }
        return view;
    }

    private static String allocate(java.sql.Connection connection, String prefix) throws java.sql.SQLException {
        String function = switch (connection.getMetaData().getDatabaseProductName()) {
            case "PostgreSQL" -> "gen_random_uuid()";
            case "MySQL", "MariaDB" -> "uuid()";
            default -> "random_uuid()";
        };
        try (var statement = connection.createStatement(); var row = statement.executeQuery("SELECT " + function)) {
            if (!row.next()) throw new java.sql.SQLException("MEMBER_NUMBER_MISSING");
            return prefix + "-" + row.getString(1);
        }
    }

    public static String number(List<?> list, String current, String prefix) {
        if (current != null && !current.isBlank()) return current;
        if (!(list instanceof SppMembers<?> members) || !TransactionSynchronizationManager.isActualTransactionActive())
            throw new BusinessException("MEMBER_TRANSACTION_REQUIRED");
        return members.jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<String>) c -> allocate(c, prefix));
    }

    private void change(T value, boolean add, Predicate<T> removable) {
        Object memberKey = key.apply(value);
        if (memberKey == null) throw new BusinessException("MEMBER_KEY_REQUIRED");
        String id = memberKey.toString();
        if (add) {
            T stored = read.apply(id);
            if (stored == null) {
                insert.accept(value);
                stored = value;
            }
            remember(value, stored);
            jdbc.update("INSERT INTO " + links + " (owner_key, member_key, sort_key) VALUES (?, ?, ?)", owner(), id, order.apply(value));
            loaded.put(id, value);
        } else {
            if (jdbc.update("DELETE FROM " + links + " WHERE owner_key=? AND member_key=?", owner(), id) == 0) return;
            if (!removable.test(value)) throw new BusinessException("QUANTUM_REMOVE_NONZERO");
            loaded.remove(id);
        }
        rows = null;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (add) return;
                for (String ref : references)
                    if (!jdbc.queryForList("SELECT 1 FROM " + ref + " WHERE member_key=?", Integer.class, id).isEmpty()) return;
                // Two paths to the same row may both have scheduled cleanup.
                if (read.apply(id) != null) delete.accept(value);
            }
            @Override public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) { loaded.clear(); rows = null; }
            }
        });
    }
}
