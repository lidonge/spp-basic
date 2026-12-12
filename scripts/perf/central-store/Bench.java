package cqs;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.sql.DataSource;

/**
 * Central quantum store benchmark harness.
 *
 * impl=floor : hand-written raw JDBC floor, same schema as JdbcQuantumJournalStore (carddemo_positions / carddemo_movements).
 * impl=gen   : generated CardDemo services through LocalGeneratedServiceRuntime (PHY decides the database).
 *
 * Every point prints one TSV line: BENCH impl db legs dist callers ops tps p50 p99 p999 max errors conservation load.
 */
public class Bench {
    static final Map<String, String> A = new HashMap<>();

    static String arg(String k, String d) { return A.getOrDefault(k, d); }
    static int iarg(String k, int d) { return Integer.parseInt(arg(k, String.valueOf(d))); }

    interface Op { void run(long seq) throws Exception; }

    interface Workload {
        String name();
        void reset() throws Exception;              // reset store state to the seeded balances
        Op op(int thread, int callers) throws Exception;
        void closeThread(int thread) throws Exception;
        String verify() throws Exception;           // conservation check, returns "OK..." or "FAIL..."
    }

    public static void main(String[] args) throws Exception {
        for (String a : args) { int i = a.indexOf('='); if (i > 0) A.put(a.substring(0, i), a.substring(i + 1)); }
        String impl = arg("impl", "floor");
        Workload w = switch (impl) {
            case "floor" -> new Floor();
            case "gen" -> (Workload) Class.forName("cqs.Gen").getConstructor().newInstance();
            case "remote" -> (Workload) Class.forName("cqs.Remote").getConstructor().newInstance();
            case "spi" -> (Workload) Class.forName("cqs.Spi").getConstructor().newInstance();
            default -> throw new IllegalArgumentException(impl);
        };
        int warm = iarg("warm", 3), secs = iarg("secs", 8);
        for (String c : arg("callers", "1").split(",")) {
            int callers = Integer.parseInt(c);
            w.reset();
            runPoint(w, callers, warm, secs);
        }
        System.exit(0);
    }

    static void runPoint(Workload w, int callers, int warm, int secs) throws Exception {
        long[][] lat = new long[callers][];
        int[] count = new int[callers];
        AtomicInteger errors = new AtomicInteger();
        AtomicReference<Throwable> firstError = new AtomicReference<>();
        AtomicBoolean measuring = new AtomicBoolean(false), stop = new AtomicBoolean(false);
        CountDownLatch ready = new CountDownLatch(callers), done = new CountDownLatch(callers);
        Op[] ops = new Op[callers];
        for (int t = 0; t < callers; t++) ops[t] = w.op(t, callers);
        Thread[] threads = new Thread[callers];
        for (int t = 0; t < callers; t++) {
            final int tt = t;
            lat[t] = new long[1 << 21];
            threads[t] = new Thread(() -> {
                ready.countDown();
                long seq = 0;
                try {
                    while (!stop.get()) {
                        long s = System.nanoTime();
                        try { ops[tt].run(seq++); }
                        catch (Throwable e) {
                            errors.incrementAndGet(); firstError.compareAndSet(null, e);
                            continue;
                        }
                        long d = System.nanoTime() - s;
                        if (measuring.get()) {
                            int n = count[tt];
                            if (n < lat[tt].length) lat[tt][n] = d;
                            count[tt] = n + 1;
                        }
                    }
                } finally { done.countDown(); }
            }, "caller-" + t);
            threads[t].start();
        }
        ready.await();
        Thread.sleep(warm * 1000L);
        int errWarm = errors.get();
        measuring.set(true);
        long t0 = System.nanoTime();
        Thread.sleep(secs * 1000L);
        measuring.set(false);
        long t1 = System.nanoTime();
        stop.set(true);
        done.await();
        for (int t = 0; t < callers; t++) w.closeThread(t);
        long total = 0; int stored = 0;
        for (int t = 0; t < callers; t++) { total += count[t]; stored += Math.min(count[t], lat[t].length); }
        long[] all = new long[stored]; int k = 0;
        for (int t = 0; t < callers; t++) { int n = Math.min(count[t], lat[t].length); System.arraycopy(lat[t], 0, all, k, n); k += n; }
        Arrays.sort(all);
        double tps = total / ((t1 - t0) / 1e9);
        String conservation = w.verify();
        String load = Files.readString(Path.of("/proc/loadavg")).trim().split(" ")[0];
        System.out.printf(Locale.ROOT, "BENCH\t%s\tcallers=%d\tops=%d\ttps=%.0f\tp50=%.1f\tp99=%.1f\tp999=%.1f\tmax=%.1f\terrors=%d(warm %d)\t%s\tload1=%s%n",
                w.name(), callers, total, tps, pct(all, 0.50), pct(all, 0.99), pct(all, 0.999),
                all.length == 0 ? 0 : all[all.length - 1] / 1000.0, errors.get(), errWarm, conservation, load);
        if (firstError.get() != null) {
            System.out.println("FIRST_ERROR " + firstError.get());
            Throwable c = firstError.get().getCause();
            while (c != null) { System.out.println("  CAUSE " + c); c = c.getCause(); }
            if (Boolean.getBoolean("bench.trace")) firstError.get().printStackTrace(System.out);
        }
    }

    /** microseconds */
    static double pct(long[] sorted, double p) {
        if (sorted.length == 0) return 0;
        int i = (int) Math.min(sorted.length - 1, Math.ceil(p * sorted.length) - 1);
        return sorted[Math.max(0, i)] / 1000.0;
    }

    static DataSource rawDataSource(String url) {
        String user = arg("user", null), pass = arg("pass", null);
        return new com.servpp.service.jdbc.DriverManagerJdbcDataSource(
                "org.postgresql.Driver", url, user, pass);
    }

    /** The benchmark database: PostgreSQL only (H2 benchmarks were removed), url=jdbc:postgresql://... is required. */
    static String pgUrl() {
        String url = arg("url", null);
        if (url == null || !url.startsWith("jdbc:postgresql:"))
            throw new IllegalArgumentException("url=jdbc:postgresql://host:port/db is required (PostgreSQL only)");
        return url;
    }

    // --------------------------------------------------------------------------------------------------- floor
    /** Hand-written raw floor: one held connection per caller, prepared statements reused, sorted row locks. */
    static final class Floor implements Workload {
        final String url = pgUrl();
        final int legs = iarg("legs", 2), accounts = iarg("accounts", 10000);
        final boolean hot = arg("dist", "spread").equals("hot");
        final DataSource ds = rawDataSource(url);
        final Connection[] conns = new Connection[256];
        static final String P = "carddemo_positions", J = "carddemo_movements";
        static final BigDecimal SEED = new BigDecimal(1_000_000_000L);
        BigDecimal seededTotal;

        public String name() { return "floor\t" + "pg" + "\tlegs=" + legs + "\t" + (hot ? "hot" : "spread"); }

        public void reset() throws Exception {
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                // DDL identical to JdbcQuantumJournalStore (decimal storage)
                s.execute("create table if not exists " + J + " (transaction_id varchar(128) not null, boundary_service_id varchar(512) not null, status varchar(32) not null, sequence_no integer not null, group_id varchar(256) not null, attribute_id varchar(512) not null, object_id varchar(512) not null, before_value decimal(38, 12) not null, delta_value decimal(38, 12) not null, after_value decimal(38, 12) not null, primary key (transaction_id, sequence_no))");
                s.execute("create table if not exists " + P + " (attribute_id varchar(512) not null, object_id varchar(512) not null, group_id varchar(256) not null, boundary_service_id varchar(512) not null, transaction_id varchar(128) not null, current_value decimal(38, 12) not null, primary key (attribute_id, object_id))");
                s.execute("truncate table " + J);
                s.execute("truncate table " + P);
                c.setAutoCommit(false);
                try (PreparedStatement ins = c.prepareStatement("insert into " + P + " values (?, ?, 'seed', '', '', ?)")) {
                    int n = 0;
                    for (int j = 0; j < legs / 2; j++)
                        for (int a = 0; a < accounts; a++) {
                            ins.setString(1, "Account.q" + j); ins.setString(2, "A" + a); ins.setBigDecimal(3, SEED); ins.addBatch();
                            ins.setString(1, "Leg.q" + j); ins.setString(2, "L" + a); ins.setBigDecimal(3, BigDecimal.ZERO); ins.addBatch();
                            if (++n % 1000 == 0) ins.executeBatch();
                        }
                    ins.executeBatch();
                }
                c.commit();
                c.setAutoCommit(true); s.execute("vacuum analyze " + P);
            }
            seededTotal = SEED.multiply(BigDecimal.valueOf((long) accounts * (legs / 2)));
        }

        public Op op(int thread, int callers) throws Exception {
            Connection c = ds.getConnection();
            c.setAutoCommit(false);
            conns[thread] = c;
            PreparedStatement lock = c.prepareStatement("select current_value from " + P + " where attribute_id = ? and object_id = ? for update");
            PreparedStatement journal = c.prepareStatement("insert into " + J + " (transaction_id, boundary_service_id, status, sequence_no, group_id, attribute_id, object_id, before_value, delta_value, after_value) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
            PreparedStatement update = c.prepareStatement("update " + P + " set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ? where attribute_id = ? and object_id = ?");
            int n = legs;
            String[] attr = new String[n], obj = new String[n];
            BigDecimal[] before = new BigDecimal[n], delta = new BigDecimal[n];
            Integer[] order = new Integer[n];
            SplittableRandom rnd = new SplittableRandom(thread * 7919L + 1);
            BigDecimal amount = BigDecimal.ONE;
            return seq -> {
                int acct = hot ? 0 : rnd.nextInt(accounts), leg = hot ? 0 : rnd.nextInt(accounts);
                for (int j = 0; j < n / 2; j++) {
                    attr[2 * j] = "Account.q" + j; obj[2 * j] = "A" + acct; delta[2 * j] = amount.negate();
                    attr[2 * j + 1] = "Leg.q" + j; obj[2 * j + 1] = "L" + leg; delta[2 * j + 1] = amount;
                }
                for (int i = 0; i < n; i++) order[i] = i;
                Arrays.sort(order, (x, y) -> { int r = attr[x].compareTo(attr[y]); return r != 0 ? r : obj[x].compareTo(obj[y]); });
                String tx = "f" + thread + "-" + seq;
                try {
                    // 1. lock positions in a global order (deadlock-free), read balances
                    for (int i : order) {
                        lock.setString(1, attr[i]); lock.setString(2, obj[i]);
                        try (ResultSet rs = lock.executeQuery()) {
                            if (!rs.next()) throw new IllegalStateException("not provisioned " + attr[i] + "/" + obj[i]);
                            before[i] = rs.getBigDecimal(1);
                        }
                    }
                    // 2. bounds + conservation (unbounded positions in this workload; the check still runs)
                    BigDecimal sum = BigDecimal.ZERO;
                    for (int i = 0; i < n; i++) {
                        BigDecimal after = before[i].add(delta[i]);
                        if (after.precision() > 38) throw new IllegalStateException("overflow");
                        sum = sum.add(delta[i]);
                    }
                    if (sum.signum() != 0) throw new IllegalStateException("not conserved");
                    // 3. journal append = idempotency receipt (primary key transaction_id, sequence_no)
                    for (int i = 0; i < n; i++) {
                        journal.setString(1, tx); journal.setString(2, "floor"); journal.setString(3, "COMMITTED");
                        journal.setInt(4, i); journal.setString(5, "transfer"); journal.setString(6, attr[i]); journal.setString(7, obj[i]);
                        journal.setBigDecimal(8, before[i]); journal.setBigDecimal(9, delta[i]); journal.setBigDecimal(10, before[i].add(delta[i]));
                        journal.addBatch();
                    }
                    journal.executeBatch();
                    // 4. balance update
                    for (int i = 0; i < n; i++) {
                        update.setString(1, "transfer"); update.setString(2, "floor"); update.setString(3, tx);
                        update.setBigDecimal(4, before[i].add(delta[i])); update.setString(5, attr[i]); update.setString(6, obj[i]);
                        update.addBatch();
                    }
                    update.executeBatch();
                    c.commit();
                } catch (Exception e) {
                    c.rollback();
                    throw e;
                }
            };
        }

        public void closeThread(int thread) throws Exception { if (conns[thread] != null) { conns[thread].close(); conns[thread] = null; } }

        public String verify() throws Exception { return Conservation.check(ds, P, J, seededTotal, SEED, "Account.q%", "Leg.q%"); }
    }

    // --------------------------------------------------------------------------------------------------- conservation
    static final class Conservation {
        /**
         * Sum of balances unchanged; every transaction nets to zero; and for every position
         * seed + sum(committed journal deltas) == current value. Accounts are seeded with {@code seed}, legs with 0.
         */
        static String check(DataSource ds, String p, String j, BigDecimal seededTotal, BigDecimal seed, String accountLike, String legLike) throws SQLException {
            String where = "(attribute_id like '" + accountLike + "' or attribute_id like '" + legLike + "')";
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                BigDecimal total;
                try (ResultSet rs = s.executeQuery("select coalesce(sum(current_value), 0) from " + p + " where " + where)) { rs.next(); total = rs.getBigDecimal(1); }
                long unbalanced;
                try (ResultSet rs = s.executeQuery("select count(*) from (select transaction_id from " + j + " where " + where + " group by transaction_id having sum(delta_value) <> 0) x")) { rs.next(); unbalanced = rs.getLong(1); }
                Map<String, BigDecimal> sums = new HashMap<>();
                try (ResultSet rs = s.executeQuery("select attribute_id, object_id, sum(delta_value) from " + j + " where " + where
                        + " and status = 'COMMITTED' group by attribute_id, object_id")) {
                    while (rs.next()) sums.put(rs.getString(1) + "\u0000" + rs.getString(2), rs.getBigDecimal(3));
                }
                long drift = 0;
                String accountPrefix = accountLike.replace("%", "");
                try (ResultSet rs = s.executeQuery("select attribute_id, object_id, current_value from " + p + " where " + where)) {
                    while (rs.next()) {
                        BigDecimal base = rs.getString(1).startsWith(accountPrefix) ? seed : BigDecimal.ZERO;
                        BigDecimal expected = base.add(sums.getOrDefault(rs.getString(1) + "\u0000" + rs.getString(2), BigDecimal.ZERO));
                        if (expected.compareTo(rs.getBigDecimal(3)) != 0) drift++;
                    }
                }
                long journalRows;
                try (ResultSet rs = s.executeQuery("select count(*) from " + j + " where " + where)) { rs.next(); journalRows = rs.getLong(1); }
                boolean ok = total.compareTo(seededTotal) == 0 && unbalanced == 0 && drift == 0;
                return (ok ? "conservation=OK" : "conservation=FAIL") + "(total=" + total.stripTrailingZeros().toPlainString() + " seeded=" + seededTotal.toPlainString()
                        + " unbalancedTx=" + unbalanced + " drift=" + drift + " journalRows=" + journalRows + ")";
            }
        }
    }
}
