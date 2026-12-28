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
    /**
     * Sets the owner column value on a member of an owner-scoped array (its key is unique only within one array of one
     * owner): the row is identified by that value and the key. Null when the member key is system-wide.
     */
    private final BiConsumer<T, String> placed;
    private final Function<T, String> placedIn;
    /** The invocation's unit of work: the baseline of each member row read or written lives there. */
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
                           UnaryOperator<List<T>> materialize, UnaryOperator<T> image, Function<T, String> placedIn,
                           BiConsumer<T, String> placed) {
        public Shape(String links, List<String> references, Function<T,Object> key, Function<T,Object> order,
                     Function<String,T> read, Consumer<T> insert, Consumer<T> delete,
                     UnaryOperator<List<T>> materialize, UnaryOperator<T> image) {
            this(links, references, key, order, read, insert, delete, materialize, image, null, null);
        }
    }

    public SppMembers(JdbcTemplate jdbc, String links, Object owner, List<String> references, Function<T,Object> key,
                      Function<T,Object> order, Function<String,T> read, Consumer<T> insert, Consumer<T> delete,
                      UnaryOperator<List<T>> materialize, UnaryOperator<T> image, UnitOfWork work) {
        this(jdbc, new Shape<>(links, references, key, order, read, insert, delete, materialize, image), owner, work);
    }

    /** An owner-scoped array: {@code placedIn} reads and {@code placed} sets the owner column value of a member. */
    public SppMembers(JdbcTemplate jdbc, String links, Object owner, List<String> references, Function<T,Object> key,
                      Function<T,Object> order, Function<String,T> read, Consumer<T> insert, Consumer<T> delete,
                      UnaryOperator<List<T>> materialize, UnaryOperator<T> image, UnitOfWork work,
                      Function<T, String> placedIn, BiConsumer<T, String> placed) {
        this(jdbc, new Shape<>(links, references, key, order, read, insert, delete, materialize, image, placedIn, placed), owner, work);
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
        this.placed = shape.placed();
        this.placedIn = shape.placedIn();
        this.work = work;
    }

    private String owner() {
        if (owner == null) owner = ownerRef.toString();
        return owner;
    }

    // ----- owner-scoped member keys: the row is the member of one array (links table) of one owner

    private static final int OWNER_LENGTH = 512;
    private String scope;

    /** The owner column value of this array and owner; refused, never cut, when longer than the column. */
    private String scope() {
        if (scope == null) {
            scope = encode(links, owner());
            if (scope.length() > OWNER_LENGTH) throw BusinessException.executionFailure("MEMBER_OWNER_TOO_LONG");
        }
        return scope;
    }

    private static String encode(String... parts) {
        var encoded = new StringJoiner(".", "spp-composite:", "");
        for (String part : parts)
            encoded.add(Base64.getUrlEncoder().withoutPadding().encodeToString(part.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return encoded.toString();
    }

    private static String part(String id, int index) {
        String[] parts = id.substring("spp-composite:".length()).split("\\.", -1);
        return new String(Base64.getUrlDecoder().decode(parts[index]), java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * The owner column value of an owner-scoped member, or, while it is in no array yet, that of the array the update
     * appends it to (a settlement registers its positions before the append). Null when neither names one.
     */
    public static String placedOr(String placed, List<?> list) {
        if (placed != null) return placed;
        return list instanceof SppMembers<?> members && members.placed != null ? members.scope() : null;
    }

    /** The owner column value of an owner-scoped row identity the view passes to its read. */
    public static String scopeOf(String id) { return part(id, 0); }

    /** The member key of an owner-scoped row identity the view passes to its read. */
    public static String keyOf(String id) { return part(id, 1); }

    /** The identity of the row of member key {@code id} as the read takes it: the key, or the owner column value and key. */
    private String rowId(String id) {
        return placed == null ? id : encode(scope(), id);
    }

    private static final Object MEMBERSHIPS = new Object();

    /**
     * The arrays each owner-scoped member object is in during the transaction, from the array it was read from or last
     * added to (its owner column value) and the transaction's additions and removals.
     */
    @SuppressWarnings("unchecked")
    private static Map<Object, Set<String>> memberships() {
        var map = (Map<Object, Set<String>>) TransactionSynchronizationManager.getResource(MEMBERSHIPS);
        if (map == null) {
            var created = new IdentityHashMap<Object, Set<String>>();
            TransactionSynchronizationManager.bindResource(MEMBERSHIPS, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    for (var scopes : created.values())
                        if (scopes.size() > 1) throw new BusinessException("MEMBER_SHARED_WITHOUT_GLOBAL_KEY");
                }
                @Override public void afterCompletion(int status) {
                    if (TransactionSynchronizationManager.hasResource(MEMBERSHIPS)) TransactionSynchronizationManager.unbindResource(MEMBERSHIPS);
                }
            });
            map = created;
        }
        return map;
    }

    private Set<String> scopes(T value, String current) {
        return memberships().computeIfAbsent(value, k -> {
            var scopes = new LinkedHashSet<String>();
            if (current != null) scopes.add(current);
            return scopes;
        });
    }

    private T load(String id) {
        return loaded.computeIfAbsent(id, k -> {
            T value = read.apply(rowId(k));
            remember(value, value);
            if (value != null) stored().add(value);
            if (work != null && value != null) seen().add(row(k));
            return value;
        });
    }

    private static final Object STORED = new Object();

    /**
     * The member objects the transaction holds as stored rows: read through a view, or inserted or linked by one. A
     * system-wide key already stored is another member's only when the object is none of these.
     */
    @SuppressWarnings("unchecked")
    private static Set<Object> stored() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return Collections.newSetFromMap(new IdentityHashMap<>());
        var set = (Set<Object>) TransactionSynchronizationManager.getResource(STORED);
        if (set == null) {
            Set<Object> created = Collections.newSetFromMap(new IdentityHashMap<>());
            TransactionSynchronizationManager.bindResource(STORED, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (TransactionSynchronizationManager.hasResource(STORED)) TransactionSynchronizationManager.unbindResource(STORED);
                }
            });
            set = created;
        }
        return set;
    }

    /** Whether {@code value} is the stored member: read or written by a view in this transaction, or read by a repository find. */
    private boolean isStored(T value) {
        return stored().contains(value) || work != null && (work.isIdentified(value) || work.baseline(value) != null);
    }

    /**
     * A system-wide key identifies one row: a new member must not take the key of a stored member another owner of this
     * collection holds, or both owners would read and write that one row.
     */
    private void rejectOtherOwner(String id) {
        if (!jdbc.queryForList("SELECT owner_key FROM " + links + " WHERE member_key=? AND owner_key<>?", String.class, id, owner()).isEmpty())
            throw new BusinessException("MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS");
    }

    /** The member rows that stored-collection views read or attached in one invocation (held by its unit of work). */
    private static final class Rows {
        private final Set<String> seen = new HashSet<>();
    }

    private Set<String> seen() {
        return work.view(work, Rows.class, Rows::new).seen;
    }

    /** The member row {@code id} of this member table (every view of the member type has the same references). */
    private String row(String id) {
        return references + "/" + id;
    }

    /** The baseline of {@code member}: an independent image of the row {@code stored} as read or inserted, once per member. */
    private void remember(T member, T stored) {
        if (work != null && member != null && stored != null && work.baseline(member) == null) work.remember(member, image.apply(stored));
    }

    /**
     * called by the owner's generated built-in update right after the owner row is written.
     * {@code write} is the generated write of one member: it compares the member with its baseline over the ordinary
     * columns, returns false for an unchanged one (no statement), else checks and writes it as an ordinary update of the
     * member table and advances the baseline. Only the members this view loaded are candidates; a removed one is not.
     * A member whose key no longer names its row is refused. The database rollback undoes a write; the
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
        requireStored(list);
        if (!(list instanceof SppMembers<T> members) || !TransactionSynchronizationManager.isActualTransactionActive())
            throw new BusinessException("MEMBER_TRANSACTION_REQUIRED");
        members.change(value, add, removable);
    }

    /**
     * The built-in insert of an owner, right after its row: stores the members the request supplied inside the owner's
     * stored collection, each through {@link #change} with {@code add}, the path of {@code +=}. Returns the owner's stored
     * view, which the generated insert installs as the owner's collection, as after a read, also when the request supplied
     * none, so that a later {@code +=} in the same call reaches it; a collection that is already a stored view is returned
     * as it is. A member without its key is refused as in {@code +=}; none is numbered here (a {@code number(...)} rule is
     * only accepted on a {@code +=} service).
     */
    /**
     * += and -= need an owner whose collection is a stored view (native: JdbcMembers.change): one a read built or a
     * keyed owner's insert installed. Any other owner is the business rejection STORED_COLLECTION_OWNER_REQUIRED
     * (HTTP 400), checked before a business number is issued for the member.
     */
    private static void requireStored(List<?> list) {
        if (!(list instanceof SppMembers<?>)) throw BusinessException.checkRejection("STORED_COLLECTION_OWNER_REQUIRED");
    }

    public static <T> List<T> insertSupplied(List<T> supplied, SppMembers<T> view) {
        if (supplied instanceof SppMembers) return supplied;
        if (supplied == null) return view;
        for (T member : new ArrayList<>(supplied)) {
            if (member == null) continue;
            change(view, member, true, m -> true);
        }
        return view;
    }

    private static final Uuid7 ISSUER = new Uuid7(System::currentTimeMillis, new java.security.SecureRandom()::nextLong);

    // uuid7:begin (the same text in every target; Uuid7IssuersTest pins it)
    /** RFC 9562 UUIDv7 text: 48-bit milliseconds, version 7, a 12-bit counter, variant 10, 62 random bits. */
    static final class Uuid7 {
        private final java.util.concurrent.atomic.AtomicLong last = new java.util.concurrent.atomic.AtomicLong();
        private final java.util.function.LongSupplier clock;
        private final java.util.function.LongSupplier random;

        Uuid7(java.util.function.LongSupplier clock, java.util.function.LongSupplier random) {
            this.clock = clock;
            this.random = random;
        }

        /** Strictly increasing inside this process: a burst past 4096 in a millisecond carries into the time, a clock that steps back keeps counting. */
        String next() {
            long now = clock.getAsLong() << 12;
            long stamp = last.updateAndGet(previous -> Math.max(now, previous + 1));
            return format(stamp, random.getAsLong());
        }

        static String format(long stamp, long random) {
            long high = ((stamp >>> 12) << 16) | 0x7000L | (stamp & 0xFFFL);
            long low = (random & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
            return new java.util.UUID(high, low).toString();
        }
    }
    // uuid7:end

    public static String number(List<?> list, String current, String prefix) {
        if (current != null && !current.isBlank()) return current;
        requireStored(list);
        if (!(list instanceof SppMembers<?>) || !TransactionSynchronizationManager.isActualTransactionActive())
            throw new BusinessException("MEMBER_TRANSACTION_REQUIRED");
        return prefix + "-" + ISSUER.next();
    }

    /**
     * Whether {@code value}, appended under the key of the stored row {@code stored}, is a new object that collides with
     * that row rather than the member or a copy of it: it is not the stored instance, has no baseline, and no view
     * read or attached a member under this key in this invocation (a copy is always taken from such a member). Its
     * values are then dropped and the stored row is kept (docs/reference/app-collection-bindings.md); the owner's
     * update does not write the new object over the stored row.
     */
    private boolean collides(T value, T stored, String id) {
        return work != null && value != stored && work.baseline(value) == null && !seen().contains(row(id));
    }

    private void change(T value, boolean add, Predicate<T> removable) {
        Object memberKey = key.apply(value);
        if (memberKey == null) throw new BusinessException("MEMBER_KEY_REQUIRED");
        // An empty text key could never be addressed again: refused where a member joins
        // (insert, +=). A -= of one that an earlier version stored still goes through.
        // Not trimmed: spaces are a key.
        if (add && memberKey instanceof CharSequence text && text.isEmpty()) throw new BusinessException("MEMBER_KEY_REQUIRED");
        String id = memberKey.toString();
        if (placed != null) { changeScoped(value, id, add, removable); return; }
        if (add) {
            T stored = read.apply(id);
            T member = value;
            if (stored == null) {
                insert.accept(value);
                stored = value;
            } else if (!isStored(value)) {
                rejectOtherOwner(id);
                // A new object carrying the key of a stored member that no view read or attached in this invocation: the
                // stored row is kept and the object's values are dropped
                if (collides(value, stored, id)) member = stored;
            }
            remember(member, stored);
            if (work != null) seen().add(row(id));
            link(id, member);
            stored().add(member);
            loaded.put(id, member);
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
                // A deleted row is no longer this member's: appended again, it is a new member.
                stored().remove(value);
            }
            @Override public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) { loaded.clear(); rows = null; }
            }
        });
    }

    /**
     * Links the member under this owner. In an owner-scoped array the array already holding the key is the business
     * rejection of {@code unique}; in a system-wide key's array a duplicate (the order key) is the business rejection
     * MEMBER_WRITE_FAILED, as on native.
     */
    private void link(String id, T value) {
        try {
            jdbc.update("INSERT INTO " + links + " (owner_key, member_key, sort_key) VALUES (?, ?, ?)", owner(), id, order.apply(value));
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw new BusinessException(placed == null ? "MEMBER_WRITE_FAILED" : "MEMBER_KEY_NOT_UNIQUE");
        }
    }

    /**
     * An owner-scoped array: the member's row is the one of this array and owner and its key. Added, a new row is
     * inserted (a member moved here from another array gets a new row; its removal from the old one requires its
     * quantum values to be zero); an existing row is this member only when it is the instance this view read for it.
     * Removed, its row goes at commit. A member in two arrays at commit is refused.
     */
    private void changeScoped(T value, String id, boolean add, Predicate<T> removable) {
        String scope = scope();
        if (add) {
            var freed = vacated(false).remove(rowId(id));
            if (freed != null && freed.member() != value) replace(id, freed);
            T stored = read.apply(rowId(id));
            // The stored row is this member when the view read it as this object, or the object came from this row.
            if (stored != null && loaded.get(id) != value && !scope.equals(ownerOf(value)))
                throw new BusinessException("MEMBER_KEY_NOT_UNIQUE");
            var scopes = scopes(value, ownerOf(value));
            placed.accept(value, scope);
            if (stored == null) {
                try { insert.accept(value); }
                catch (org.springframework.dao.DuplicateKeyException duplicate) { throw new BusinessException("MEMBER_KEY_NOT_UNIQUE"); }
                stored = value;
            }
            remember(value, stored);
            link(id, value);
            scopes.add(scope);
            loaded.put(id, value);
        } else {
            if (jdbc.update("DELETE FROM " + links + " WHERE owner_key=? AND member_key=?", owner(), id) == 0) return;
            if (!removable.test(value)) throw new BusinessException("QUANTUM_REMOVE_NONZERO");
            var scopes = scopes(value, ownerOf(value));
            scopes.remove(scope);
            // Its later movement belongs to the array it is still in.
            if (scope.equals(ownerOf(value)) && !scopes.isEmpty()) placed.accept(value, scopes.iterator().next());
            loaded.remove(id);
            T row = image.apply(value);
            placed.accept(row, scope);
            vacated(true).put(rowId(id), new Vacated(value, row, removable));
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (!jdbc.queryForList("SELECT 1 FROM " + links + " WHERE owner_key=? AND member_key=?", Integer.class,
                            owner(), id).isEmpty()) return;
                    if (read.apply(rowId(id)) != null) delete.accept(row);
                }
            });
        }
        rows = null;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) { loaded.clear(); rows = null; }
            }
        });
    }

    private static final Object VACATED = new Object();

    /** A member the transaction removed from an owner-scoped array: the object, its row image and the removal rule it passed. */
    private record Vacated(Object member, Object row, Predicate<?> removable) { }

    /**
     * The rows of owner-scoped arrays whose member the transaction removed, by row identity: the key is free again in
     * that array until the transaction ends. A resource of the transaction, unbound when it completes.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Vacated> vacated(boolean create) {
        var map = (Map<String, Vacated>) TransactionSynchronizationManager.getResource(VACATED);
        if (map == null) {
            if (!create) return new HashMap<>();
            var created = new HashMap<String, Vacated>();
            TransactionSynchronizationManager.bindResource(VACATED, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (TransactionSynchronizationManager.hasResource(VACATED)) TransactionSynchronizationManager.unbindResource(VACATED);
                }
            });
            map = created;
        }
        return map;
    }

    /**
     * Another object takes the key of a member the transaction removed from this array: the old row goes now, as it
     * would at commit, and the old object is no longer the row's member. The database decides: a row this array still
     * links keeps the key taken. Its quantum values must be zero, as at the removal.
     */
    @SuppressWarnings("unchecked")
    private void replace(String id, Vacated freed) {
        if (!jdbc.queryForList("SELECT 1 FROM " + links + " WHERE owner_key=? AND member_key=?", Integer.class, owner(), id).isEmpty())
            throw new BusinessException("MEMBER_KEY_NOT_UNIQUE");
        T old = (T) freed.member();
        T current = read.apply(rowId(id));
        if (current != null) {
            if (!((Predicate<T>) freed.removable()).test(current)) throw new BusinessException("QUANTUM_REMOVE_NONZERO");
            delete.accept((T) freed.row());
        }
        stored().remove(old);
        if (work != null) work.forgetBaseline(old);
        if (scope().equals(ownerOf(old))) placed.accept(old, null);
    }

    /** The owner column value a member carries: the array it was read from or last added to (null for a new member). */
    private String ownerOf(T value) {
        return placedIn.apply(value);
    }
}
