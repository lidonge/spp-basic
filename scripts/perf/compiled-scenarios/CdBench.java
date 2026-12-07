package demo.carddemo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Closed-loop benchmark of CardDemo generated scenarios versus a hand-written floor.
 * -Dwl=billpay|txnadd|acctupd|posting -Dmode=gen|floor -Ddb=h2|pg -Dthreads=1,4,16,64 -Dsecs=10 -Dwarm=5
 * Only the scenario calls are timed; request construction (front-end decode) is outside the timer,
 * and throughput is sum over callers of ops / busy time.
 */
public final class CdBench {
    static final ObjectMapper M = new ObjectMapper();
    static final String MODEL = "demo.carddemo.carddemo.model.";
    static String wl, mode, db;
    static JsonNode tpl;
    static LocalGeneratedServiceRuntime runtime;
    static DataSource ds;
    static Floor floor;
    /** Starts above the captured difftest position ids (e.g. 00000000001/1) so generated positions never reuse the verify position. */
    static final AtomicLong SEQ = new AtomicLong(1_000_000);
    static final AtomicLong ERRORS = new AtomicLong();
    static volatile String firstError;

    public static void main(String[] args) throws Exception {
        wl = System.getProperty("wl", "billpay");
        mode = System.getProperty("mode", "gen");
        db = System.getProperty("db", "h2");
        int secs = Integer.getInteger("secs", 10), warm = Integer.getInteger("warm", 5);
        int[] threads = Arrays.stream(System.getProperty("threads", "1,4,16,64").split(",")).mapToInt(Integer::parseInt).toArray();
        tpl = M.readTree(Files.readString(Path.of(System.getProperty("templates"), wl + ".json")));
        ds = "pg".equals(db)
                ? new DriverManagerJdbcDataSource("org.postgresql.Driver", System.getProperty("pgurl",
                "jdbc:postgresql://127.0.0.1:55432/carddemo"), "perfcs", "perfcs")
                : new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:carddemo;DB_CLOSE_DELAY=-1", null, null);
        if (mode.equals("gen")) {
            runtime = LocalGeneratedServiceRuntime.jsonSnapshots(ds, M, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "cardDemo");
        } else {
            floor = Floor.create(wl, db);
        }
        int maxThreads = Arrays.stream(threads).max().orElse(1);
        if (wl.equals("acctupd")) AcctState.seed(maxThreads);
        if (Boolean.getBoolean("h2trace")) try (var c = ds.getConnection(); var st = c.createStatement()) { st.execute("SET TRACE_LEVEL_SYSTEM_OUT 3"); }
        verifyOnce();
        if (Boolean.getBoolean("h2trace")) try (var c = ds.getConnection(); var st = c.createStatement()) { st.execute("SET TRACE_LEVEL_SYSTEM_OUT 0"); }
        if (Boolean.getBoolean("traceonly")) return;
        int gw = Integer.getInteger("globalwarm", 10);
        if (gw > 0) run(Math.min(4, maxThreads), gw, false);
        if (System.getProperty("profstart") != null) {
            ProcessBuilder pb = new ProcessBuilder(System.getProperty("profstart").replace("PID", String.valueOf(ProcessHandle.current().pid())).split(" "));
            pb.inheritIO().start(); Thread.sleep(500);
        }
        for (int n : threads) {
            run(n, warm, false);
            run(n, secs, true);
        }
        if (ERRORS.get() > 0) {
            System.out.println("ERRORS " + ERRORS.get() + " first=" + firstError);
            System.exit(3);
        }
    }

    /** Runs one request and compares the scenario outputs with the captured difftest responses. */
    static void verifyOnce() throws Exception {
        if (!mode.equals("gen")) { floor.op(0, 0); return; }
        var outs = new ArrayList<JsonNode>();
        Object[] reqs = build(0, 0, true);
        for (int k = 0; k < reqs.length; k++) {
            runtime.executeGeneratedService("carddemo." + tpl.get(k).get("scenario").asText(), reqs[k]);
            outs.add(M.valueToTree(reqs[k]));
        }
        for (int k = 0; k < reqs.length; k++) {
            JsonNode expect = tpl.get(k).get("expect");
            JsonNode got = outs.get(k);
            for (var it = expect.fieldNames(); it.hasNext(); ) {
                String f = it.next();
                if (f.endsWith("Fixture")) continue;
                if (!normalize(expect.get(f)).equals(normalize(got.get(f))))
                    throw new IllegalStateException("parity " + wl + " step " + k + " field " + f + "\n expect " + expect.get(f) + "\n got    " + got.get(f));
            }
        }
        System.out.println("VERIFY " + wl + " outputs match captured difftest responses");
    }

    static JsonNode normalize(JsonNode n) { try { return n == null ? M.nullNode() : M.readTree(M.writeValueAsString(n)); } catch (Exception e) { throw new RuntimeException(e); } }

    /** Builds the requests of one business operation (one per scenario step). */
    static Object[] build(int thread, long seq, boolean verify) throws Exception {
        Object[] out = new Object[tpl.size()];
        for (int k = 0; k < tpl.size(); k++) {
            ObjectNode req = tpl.get(k).get("request").deepCopy();
            mutate(k, req, thread, seq, verify);
            String scen = tpl.get(k).get("scenario").asText();
            out[k] = M.treeToValue(req, Class.forName(MODEL + Character.toUpperCase(scen.charAt(0)) + scen.substring(1) + "Request"));
        }
        return out;
    }

    static void mutate(int step, ObjectNode req, int thread, long seq, boolean verify) {
        if (verify) {
            if (wl.equals("acctupd") && step == 1) AcctState.images(req, 0, 0, true);
            return;
        }
        switch (wl) {
            case "billpay" -> {
                String pos = String.format("%011d/%d", thread, seq);
                ((ObjectNode) req.get("billPaymentAccount")).put("positionId", pos);
                if (req.has("billPaymentLeg")) ((ObjectNode) req.get("billPaymentLeg")).put("positionId", pos);
            }
            case "posting" -> {
                String pos = String.format("t%02d%013d/1", thread, seq);
                ((ObjectNode) req.get("postingFacts")).put("positionId", pos);
                ((ObjectNode) req.get("postingLegs")).put("positionId", pos);
            }
            case "acctupd" -> { if (step == 1) AcctState.next(req, thread); }
            default -> { }
        }
    }

    static void check(Object[] reqs) {
        switch (wl) {
            case "billpay" -> {
                var s = (demo.carddemo.carddemo.model.SettleBillPaymentRequest) reqs[1];
                if (s.getBillPaymentLeg().getClearing() != 12345L) fail("billpay clearing " + s.getBillPaymentLeg().getClearing());
            }
            case "posting" -> {
                var p = (demo.carddemo.carddemo.model.PostCardTransactionRequest) reqs[0];
                if (!"Posted".equals(String.valueOf(p.getPostingPlan().getOutcome()))) fail("posting " + p.getPostingPlan().getOutcome());
            }
            case "acctupd" -> {
                var s = (demo.carddemo.carddemo.model.SaveCardAccountUpdateRequest) reqs[1];
                if (!"Saved".equals(String.valueOf(s.getAccountUpdatePlan().getOutcome()))) fail("acctupd " + s.getAccountUpdatePlan().getOutcome());
            }
            case "txnadd" -> {
                var r = (demo.carddemo.carddemo.model.ReportTransactionAddRequest) reqs[2];
                if (!"Added".equals(String.valueOf(r.getTransactionAddPlan().getOutcome()))) fail("txnadd " + r.getTransactionAddPlan().getOutcome());
            }
            default -> { }
        }
    }

    static void fail(String why) { if (ERRORS.getAndIncrement() == 0) firstError = why; }

    static void run(int n, int secs, boolean report) throws Exception {
        long[][] lat = new long[n][];
        int[] cnt = new int[n];
        long[] busy = new long[n];
        var barrier = new CyclicBarrier(n + 1);
        long deadline[] = new long[1];
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < n; t++) {
            final int tid = t;
            Thread th = new Thread(() -> {
                long[] l = new long[1 << 20];
                int c = 0; long b = 0;
                try {
                    barrier.await();
                    final int batch = 64;
                    Object[][] reqs = new Object[batch][];
                    while (System.nanoTime() < deadline[0]) {
                        if (mode.equals("gen")) {
                            for (int i = 0; i < batch; i++) reqs[i] = build(tid, SEQ.incrementAndGet(), false);
                            for (int i = 0; i < batch; i++) {
                                long s = System.nanoTime();
                                for (int k = 0; k < reqs[i].length; k++)
                                    runtime.executeGeneratedService("carddemo." + tpl.get(k).get("scenario").asText(), reqs[i][k]);
                                long d = System.nanoTime() - s;
                                check(reqs[i]);
                                if (wl.equals("acctupd")) AcctState.committed(tid);
                                                                l[c++ & ((1 << 20) - 1)] = d; b += d;
                            }
                        } else {
                            for (int i = 0; i < batch; i++) {
                                long seq = SEQ.incrementAndGet();
                                long s = System.nanoTime();
                                floor.op(tid, seq);
                                long d = System.nanoTime() - s;
                                                                l[c++ & ((1 << 20) - 1)] = d; b += d;
                            }
                        }
                    }
                } catch (Throwable e) {
                    fail(e.toString());
                    e.printStackTrace();
                }
                lat[tid] = l; cnt[tid] = c; busy[tid] = b;
            }, "bench-" + t);
            th.start();
            ts.add(th);
        }
        deadline[0] = System.nanoTime() + secs * 1_000_000_000L;
        barrier.await();
        for (Thread th : ts) th.join();
        if (!report) return;
        int total = 0; double rate = 0;
        int kept = 0;
        for (int t = 0; t < n; t++) { total += cnt[t]; kept += Math.min(cnt[t], 1 << 20); if (busy[t] > 0) rate += cnt[t] * 1e9 / busy[t]; }
        long[] all = new long[kept];
        int p = 0;
        for (int t = 0; t < n; t++) { int k = Math.min(cnt[t], 1 << 20); System.arraycopy(lat[t], 0, all, p, k); p += k; }
        Arrays.sort(all);
        System.out.printf("RESULT wl=%s mode=%s db=%s callers=%d ops=%d ops_per_s=%.0f p50_us=%.1f p99_us=%.1f p999_us=%.1f errors=%d%n",
                wl, mode, db, n, total, rate, q(all, .5), q(all, .99), q(all, .999), ERRORS.get());
    }

    static double q(long[] a, double f) { return a.length == 0 ? 0 : a[Math.min(a.length - 1, (int) (a.length * f))] / 1000.0; }

    /** Account-update state: each caller owns disjoint accounts and toggles them between two images. */
    static final class AcctState {
        static final int PER_THREAD = 16;
        static int[][] toggles;
        static int[] cursor;
        static int[] pendingAccount;
        static JsonNode baseAccount, baseCustomer, proposedAccount, proposedCustomer;

        static String accountId(int a) { return String.format("%011d", a + 1); }
        static int customerId(int a) { return a + 7; }

        static void seed(int threads) throws Exception {
            JsonNode save = tpl.get(1);
            JsonNode images = save.get("request").get("cardAccountUpdateImages");
            baseAccount = images.get("observedAccount");
            baseCustomer = images.get("observedCustomer");
            proposedAccount = images.get("proposedAccount");
            proposedCustomer = images.get("proposedCustomer");
            toggles = new int[threads][PER_THREAD];
            cursor = new int[threads];
            pendingAccount = new int[threads];
            ObjectNode fixture = M.createObjectNode();
            ArrayNode accounts = fixture.putArray("accounts"), customers = fixture.putArray("customers");
            for (int a = 0; a < threads * PER_THREAD; a++) {
                accounts.add(((ObjectNode) baseAccount.deepCopy()).put("id", accountId(a)));
                customers.add(((ObjectNode) baseCustomer.deepCopy()).put("customer", customerId(a)));
            }
            fixture.put("failWrite", "");
            if (mode.equals("gen")) AccountUpdateFixture.seed(ds, fixture);
            else floor.seed(fixture);
        }

        static void next(ObjectNode req, int thread) {
            int slot = cursor[thread]++ % PER_THREAD;
            int a = thread * PER_THREAD + slot;
            pendingAccount[thread] = slot;
            images(req, a, toggles[thread][slot], false);
        }

        static void committed(int thread) {
            int slot = pendingAccount[thread];
            toggles[thread][slot] ^= 1;
        }

        static void images(ObjectNode req, int a, int state, boolean verify) {
            ObjectNode img = (ObjectNode) req.get("cardAccountUpdateImages");
            JsonNode oa = state == 0 ? baseAccount : proposedAccount, pa = state == 0 ? proposedAccount : baseAccount;
            JsonNode oc = state == 0 ? baseCustomer : proposedCustomer, pc = state == 0 ? proposedCustomer : baseCustomer;
            img.set("observedAccount", ((ObjectNode) oa.deepCopy()).put("id", accountId(a)));
            img.set("proposedAccount", ((ObjectNode) pa.deepCopy()).put("id", accountId(a)));
            img.set("observedCustomer", ((ObjectNode) oc.deepCopy()).put("customer", customerId(a)));
            img.set("proposedCustomer", ((ObjectNode) pc.deepCopy()).put("customer", customerId(a)));
            req.set("cardAccountUpdateRow", M.createObjectNode().put("id", accountId(a)));
            req.set("cardCustomerUpdateRow", M.createObjectNode().put("customer", customerId(a)));
            if (verify) toggles[0][0] = 1;
        }
    }
}
