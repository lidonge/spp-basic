package cqs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import demo.carddemo.carddemo.model.*;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;

/**
 * Generated path: the accepted CardDemo services, invoked through the generated runtime exactly as the front end does.
 * legs=2 : carddemo.settleBillPayment  (COBIL00C, applyBillPayment: 1 transfer, 2 positions)
 * legs=6 : carddemo.postCardTransaction (CBTRN02C, decidePosting + postMovements: 3 non-zero transfers + 1 zero transfer, 8 positions)
 * The database is chosen by the PHY on the classpath; url= must point at the same database for seeding and verification.
 */
public class Gen implements Bench.Workload {
    static final String P = "carddemo_positions", J = "carddemo_movements";
    static final BigDecimal SEED = new BigDecimal(1_000_000_000L);
    final String url = Bench.arg("url", "jdbc:h2:mem:carddemo;DB_CLOSE_DELAY=-1");
    final int legs = Bench.iarg("legs", 2), accounts = Bench.iarg("accounts", 10000);
    final boolean hot = Bench.arg("dist", "spread").equals("hot");
    final DataSource ds = Bench.rawDataSource(url);
    final LocalGeneratedServiceRuntime runtime;
    final String accountAttr, legAttr;
    final String[] accountAttrs, legAttrs;
    BigDecimal seededTotal;

    public Gen() {
        var mapper = new ObjectMapper();
        runtime = LocalGeneratedServiceRuntime.jsonSnapshots(ds, mapper, ignored -> null);
        GeneratedApplicationDeployment.install(runtime, "cardDemo");
        if (legs == 2) {
            accountAttr = "BillPaymentAccount.%"; legAttr = "BillPaymentLeg.%";
            accountAttrs = new String[]{"BillPaymentAccount.balance"}; legAttrs = new String[]{"BillPaymentLeg.clearing"};
        } else if (legs == 6) {
            accountAttr = "PostingFacts.%"; legAttr = "PostingLegs.%";
            accountAttrs = new String[]{"PostingFacts.balance", "PostingFacts.cycleCredit", "PostingFacts.cycleDebit", "PostingFacts.categoryBalance"};
            legAttrs = new String[]{"PostingLegs.clearing", "PostingLegs.creditTracking", "PostingLegs.debitTracking", "PostingLegs.categoryTracking"};
        } else throw new IllegalArgumentException("generated legs must be 2 (bill payment) or 6 (card posting)");
    }

    public String name() {
        return "gen\t" + (url.startsWith("jdbc:h2") ? "h2" : "pg") + "\tlegs=" + legs + "\t" + (hot ? "hot" : "spread");
    }

    public void reset() throws Exception {
        try { invoke("WARM", "WARMLEG", 0); }  // creates the lazily initialised tables
        catch (RuntimeException firstCallWithoutRoleRows) { if (legs == 2) throw firstCallWithoutRoleRows; }
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            for (String t : new String[]{J, P, "saga_log", "spp_object_snapshot", "spp_object_snapshot_tx_history", "spp_object_snapshot_tx_archive"}) {
                try { s.execute("truncate table " + t); } catch (SQLException ignored) { }
            }
            c.setAutoCommit(false);
            if (legs == 6) {
                // decidePosting reads the facts before the quantum stage: the role rows must exist (hydrated by positionId)
                for (String t : new String[]{"POSTING_FACTS", "POSTING_LEGS"}) s.execute("delete from " + t);
                try (PreparedStatement f = c.prepareStatement("insert into POSTING_FACTS (positionId, cardFound, accountFound, expired, amount, creditLimit) values (?, true, true, false, 1, ?)");
                     PreparedStatement l = c.prepareStatement("insert into POSTING_LEGS (positionId) values (?)")) {
                    for (int a = -1; a < accounts; a++) {
                        f.setString(1, a < 0 ? "WARM" : "A" + a); f.setLong(2, Long.MAX_VALUE / 4); f.addBatch();
                        l.setString(1, a < 0 ? "WARMLEG" : "L" + a); l.addBatch();
                        if (a % 500 == 0) { f.executeBatch(); l.executeBatch(); }
                    }
                    f.executeBatch(); l.executeBatch();
                }
            }
            try (PreparedStatement ins = c.prepareStatement("insert into " + P + " values (?, ?, 'seed', '', '', ?)")) {
                int n = 0;
                for (int a = legs == 6 ? -1 : 0; a < accounts; a++) {
                    if (a < 0) {
                        for (String attr : accountAttrs) { ins.setString(1, attr); ins.setString(2, "WARM"); ins.setBigDecimal(3, SEED); ins.addBatch(); }
                        for (String attr : legAttrs) { ins.setString(1, attr); ins.setString(2, "WARMLEG"); ins.setBigDecimal(3, BigDecimal.ZERO); ins.addBatch(); }
                        continue;
                    }
                    for (String attr : accountAttrs) { ins.setString(1, attr); ins.setString(2, "A" + a); ins.setBigDecimal(3, SEED); ins.addBatch(); }
                    for (String attr : legAttrs) { ins.setString(1, attr); ins.setString(2, "L" + a); ins.setBigDecimal(3, BigDecimal.ZERO); ins.addBatch(); }
                    if (++n % 500 == 0) ins.executeBatch();
                }
                ins.executeBatch();
            }
            c.commit();
            if (!url.startsWith("jdbc:h2")) { c.setAutoCommit(true); s.execute("vacuum analyze " + P); }
        }
        seededTotal = SEED.multiply(BigDecimal.valueOf((long) (accounts + (legs == 6 ? 1 : 0)) * accountAttrs.length));
    }

    void invoke(String account, String leg, long seq) {
        if (legs == 2) {
            var req = new SettleBillPaymentRequest();
            var acc = new BillPaymentAccount(); acc.setPositionId(account);
            var l = new BillPaymentLeg(); l.setPositionId(leg);
            var plan = new BillPaymentPlan(); plan.setOutcome(BillOutcome.ATTEMPT_PAYMENT); plan.setAmount(1L); plan.setTransactionId(seq);
            req.setBillPaymentAccount(acc); req.setBillPaymentLeg(l); req.setBillPaymentPlan(plan);
            runtime.executeGeneratedService("carddemo.settleBillPayment", req);
        } else {
            var req = new PostCardTransactionRequest();
            var f = new PostingFacts(); f.setPositionId(account); f.setCardFound(true); f.setAccountFound(true); f.setExpired(false);
            f.setAmount(1L); f.setCreditLimit(Long.MAX_VALUE / 4);
            // the front end supplies the facts decidePosting reads (as the CardDemo scenario runner does)
            long seed = SEED.longValueExact();
            f.setBalance(seed); f.setCycleCredit(seed); f.setCycleDebit(seed); f.setCategoryBalance(seed);
            var l = new PostingLegs(); l.setPositionId(leg);
            req.setPostingFacts(f); req.setPostingPlan(new PostingPlan()); req.setPostingLegs(l);
            runtime.executeGeneratedService("carddemo.postCardTransaction", req);
            if (req.getPostingPlan().getOutcome() != PostingOutcome.POSTED)
                throw new IllegalStateException("not posted: " + req.getPostingPlan().getOutcome());
        }
    }

    public Bench.Op op(int thread, int callers) {
        SplittableRandom rnd = new SplittableRandom(thread * 7919L + 1);
        return seq -> {
            int acct = hot ? 0 : rnd.nextInt(accounts), leg = hot ? 0 : rnd.nextInt(accounts);
            invoke("A" + acct, "L" + leg, seq);
        };
    }

    public void closeThread(int thread) { }

    public String verify() throws Exception {
        return Bench.Conservation.check(ds, P, J, seededTotal, SEED, accountAttr, legAttr);
    }
}
