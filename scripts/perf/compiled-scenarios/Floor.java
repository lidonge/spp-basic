package demo.carddemo;

import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

/**
 * Hand-written floor: plain Java + JDBC doing the same business reads/writes as the S++ scenario
 * (same tables and column types as the generated schema), with a pooled connection, prepared statements
 * and one local transaction. No framework, no trace, no saga log, no snapshots.
 */
abstract class Floor {
    static HikariDataSource pool;

    abstract void op(int thread, long seq) throws Exception;

    void seed(JsonNode fixture) throws Exception {}

    static Floor create(String wl, String db) throws Exception {
        HikariConfig cfg = new HikariConfig();
        if ("pg".equals(db)) {
            cfg.setJdbcUrl(System.getProperty("pgurl", "jdbc:postgresql://127.0.0.1:55432/carddemo"));
            cfg.setUsername("perfcs");
            cfg.setPassword("perfcs");
        } else {
            cfg.setJdbcUrl("jdbc:h2:mem:floor;DB_CLOSE_DELAY=-1");
        }
        cfg.setMaximumPoolSize(Integer.getInteger("pool", 80));
        cfg.setAutoCommit(false);
        pool = new HikariDataSource(cfg);
        try (Connection c = pool.getConnection(); Statement s = c.createStatement()) {
            for (String t : new String[]{"floor_movements", "floor_positions", "floor_account", "floor_customer"})
                s.execute("drop table if exists " + t);
            s.execute("""
                    create table floor_movements (
                        transaction_id varchar(128) not null, boundary_service_id varchar(512) not null,
                        status varchar(32) not null, sequence_no integer not null, group_id varchar(256) not null,
                        attribute_id varchar(512) not null, object_id varchar(512) not null,
                        before_value decimal(38, 12) not null, delta_value decimal(38, 12) not null,
                        after_value decimal(38, 12) not null, primary key (transaction_id, sequence_no))""");
            s.execute("""
                    create table floor_positions (
                        attribute_id varchar(512) not null, object_id varchar(512) not null,
                        group_id varchar(256) not null, boundary_service_id varchar(512) not null,
                        transaction_id varchar(128) not null, current_value decimal(38, 12) not null,
                        primary key (attribute_id, object_id))""");
            s.execute("""
                    create table floor_account (id varchar(11) primary key, active varchar(1), balance bigint,
                        creditLimit bigint, cashLimit bigint, opened varchar(10), expires varchar(10), reissued varchar(10),
                        credit bigint, debit bigint, zip varchar(10), accountGroup varchar(10))""");
            s.execute("""
                    create table floor_customer (customer integer primary key, first varchar(25), middle varchar(25),
                        last varchar(25), address1 varchar(50), address2 varchar(50), address3 varchar(50), state varchar(2),
                        country varchar(3), zip varchar(10), phone1 varchar(15), phone2 varchar(15), ssn integer,
                        governmentId varchar(20), birthDate varchar(10), eftAccount varchar(10), primaryHolder varchar(1),
                        fico integer)""");
            c.commit();
        }
        return switch (wl) {
            case "billpay" -> new BillPay();
            case "posting" -> new Posting();
            case "acctupd" -> new AcctUpd();
            case "txnadd" -> new TxnAdd();
            default -> throw new IllegalArgumentException(wl);
        };
    }

    // ---- quantum journal: positions + movements, same statement shapes as a hand-written ledger ----
    static final String SEL = "select current_value from floor_positions where attribute_id = ? and object_id = ? for update";
    static final String INS_POS = "insert into floor_positions (group_id, boundary_service_id, transaction_id, current_value, attribute_id, object_id) values (?, ?, ?, ?, ?, ?)";
    static final String UPD_POS = "update floor_positions set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ? where attribute_id = ? and object_id = ?";
    static final String INS_MOV = "insert into floor_movements (transaction_id, boundary_service_id, status, sequence_no, group_id, attribute_id, object_id, before_value, delta_value, after_value) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /** Applies signed deltas to the given positions in one local transaction. */
    static void transfer(String group, String objectId, String[] attrs, long[] initial, long[] delta) throws Exception {
        String tx = UUID.randomUUID().toString();
        int n = attrs.length;
        long[] before = new long[n];
        boolean[] present = new boolean[n];
        try (Connection c = pool.getConnection()) {
            try (PreparedStatement sel = c.prepareStatement(SEL)) {
                for (int i = 0; i < n; i++) {
                    sel.setString(1, attrs[i]);
                    sel.setString(2, objectId);
                    try (ResultSet rs = sel.executeQuery()) {
                        present[i] = rs.next();
                        before[i] = present[i] ? rs.getBigDecimal(1).longValueExact() : initial[i];
                    }
                }
            }
            try (PreparedStatement mov = c.prepareStatement(INS_MOV)) {
                for (int i = 0; i < n; i++) {
                    mov.setString(1, tx); mov.setString(2, "carddemoDb"); mov.setString(3, "COMMITTED");
                    mov.setInt(4, i + 1); mov.setString(5, group); mov.setString(6, attrs[i]); mov.setString(7, objectId);
                    mov.setBigDecimal(8, BigDecimal.valueOf(before[i])); mov.setBigDecimal(9, BigDecimal.valueOf(delta[i]));
                    mov.setBigDecimal(10, BigDecimal.valueOf(before[i] + delta[i]));
                    mov.addBatch();
                }
                mov.executeBatch();
            }
            try (PreparedStatement ins = c.prepareStatement(INS_POS); PreparedStatement upd = c.prepareStatement(UPD_POS)) {
                boolean anyIns = false, anyUpd = false;
                for (int i = 0; i < n; i++) {
                    PreparedStatement p = present[i] ? upd : ins;
                    p.setString(1, group); p.setString(2, "carddemoDb"); p.setString(3, tx);
                    p.setBigDecimal(4, BigDecimal.valueOf(before[i] + delta[i])); p.setString(5, attrs[i]); p.setString(6, objectId);
                    p.addBatch();
                    if (present[i]) anyUpd = true; else anyIns = true;
                }
                if (anyIns) ins.executeBatch();
                if (anyUpd) upd.executeBatch();
            }
            c.commit();
        }
    }

    static final class BillPay extends Floor {
        static final String[] ATTRS = {"BillPaymentAccount.balance", "BillPaymentLeg.clearing"};
        @Override void op(int thread, long seq) throws Exception {
            // planBillPayment: Yes / Found / balance 12345 / previousTransactionId 0
            long balance = 12345, prev = 0;
            boolean present = true; int confirmation = 1; int lookup = 0;
            if (!present || confirmation != 1 || lookup != 0 || balance <= 0) throw new IllegalStateException();
            long amount = balance % (1_000_000_000L * 100);
            long txId = (prev + 1) % (1_000_000_000L * 10_000_000L);
            if (txId != 1) throw new IllegalStateException();
            transfer("applyBillPayment", String.format("%011d/%d", thread, seq), ATTRS,
                    new long[]{balance, 0}, new long[]{-amount, amount});
        }
    }

    static final class Posting extends Floor {
        static final String[] ATTRS = {"PostingFacts.balance", "PostingFacts.cycleCredit", "PostingFacts.cycleDebit",
                "PostingFacts.categoryBalance", "PostingLegs.clearing", "PostingLegs.creditTracking",
                "PostingLegs.debitTracking", "PostingLegs.categoryTracking"};
        @Override void op(int thread, long seq) throws Exception {
            long amount = 1000, balance = 10000, limit = 40000, credit = 500, debit = -200, category = 0;
            long acctMod = 1_000_000_000L * 1000, catMod = 1_000_000_000L * 100;
            long exposure = (credit - debit + amount) % catMod;
            if (exposure > limit) throw new IllegalStateException();
            long bd = (balance + amount) % acctMod - balance, cd = (category + amount) % catMod - category;
            long crd = amount >= 0 ? (credit + amount) % acctMod - credit : 0;
            long dbd = amount < 0 ? (debit + amount) % acctMod - debit : 0;
            transfer("postMovements", String.format("t%02d%013d/1", thread, seq), ATTRS,
                    new long[]{balance, credit, debit, category, 0, 0, 0, 0},
                    new long[]{bd, crd, dbd, cd, -bd, -crd, -dbd, -cd});
        }
    }

    static final class TxnAdd extends Floor {
        volatile int sink;
        @Override void op(int thread, long seq) {
            // route, assess (required fields, formats, dates, confirmation, id), report: field checks only
            boolean[] present = {true, true, true, true, true, true, true, true, true, true, true, true};
            int outcome = 0;
            for (boolean b : present) if (!b) outcome = 1;
            long amount = 12345, id = (0 + 1);
            if (outcome == 0 && amount != 0 && id == 1) outcome = 2;
            sink = outcome;
        }
    }

    static final class AcctUpd extends Floor {
        static final String SEL_A = "select id, active, balance, creditLimit, cashLimit, opened, expires, reissued, credit, debit, zip, accountGroup from floor_account where id = ? for update";
        static final String SEL_C = "select customer, first, middle, last, address1, address2, address3, state, country, zip, phone1, phone2, ssn, governmentId, birthDate, eftAccount, primaryHolder, fico from floor_customer where customer = ? for update";
        static final String UPD_A = "update floor_account set active = ?, balance = ?, creditLimit = ?, cashLimit = ?, opened = ?, expires = ?, reissued = ?, credit = ?, debit = ?, zip = ?, accountGroup = ? where id = ?";
        static final String UPD_C = "update floor_customer set first = ?, middle = ?, last = ?, address1 = ?, address2 = ?, address3 = ?, state = ?, country = ?, zip = ?, phone1 = ?, phone2 = ?, ssn = ?, governmentId = ?, birthDate = ?, eftAccount = ?, primaryHolder = ?, fico = ? where customer = ?";
        static final String[] AC = {"id", "active", "balance", "creditLimit", "cashLimit", "opened", "expires", "reissued", "credit", "debit", "zip", "accountGroup"};
        static final String[] CC = {"customer", "first", "middle", "last", "address1", "address2", "address3", "state", "country", "zip", "phone1", "phone2", "ssn", "governmentId", "birthDate", "eftAccount", "primaryHolder", "fico"};
        Object[][] acct = new Object[2][], cust = new Object[2][];
        Object[][] comparisons;

        @Override void seed(JsonNode fixture) throws Exception {
            acct[0] = row(CdBench.AcctState.baseAccount, AC); acct[1] = row(CdBench.AcctState.proposedAccount, AC);
            cust[0] = row(CdBench.AcctState.baseCustomer, CC); cust[1] = row(CdBench.AcctState.proposedCustomer, CC);
            JsonNode cmp = CdBench.tpl.get(0).get("request").get("accountUpdateComparisons");
            comparisons = new Object[cmp.size()][];
            for (int i = 0; i < cmp.size(); i++) comparisons[i] = new Object[]{cmp.get(i).get("previous").asText(), cmp.get(i).get("proposed").asText(), cmp.get(i).get("original").asText(), cmp.get(i).get("current").asText()};
            try (Connection c = pool.getConnection();
                 PreparedStatement a = c.prepareStatement("insert into floor_account values (?,?,?,?,?,?,?,?,?,?,?,?)");
                 PreparedStatement u = c.prepareStatement("insert into floor_customer values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (JsonNode r : fixture.get("accounts")) { bind(a, row(r, AC), 0); a.addBatch(); }
                for (JsonNode r : fixture.get("customers")) { bind(u, row(r, CC), 0); u.addBatch(); }
                a.executeBatch(); u.executeBatch(); c.commit();
            }
        }

        static Object[] row(JsonNode n, String[] cols) {
            Object[] r = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) { JsonNode v = n.get(cols[i]); r[i] = v.isIntegralNumber() ? (Object) v.longValue() : v.asText(); }
            return r;
        }

        static void bind(PreparedStatement p, Object[] r, int skipKey) throws Exception {
            for (int i = 0; i < r.length; i++) { Object v = r[i]; if (v instanceof Long l) p.setLong(i + 1, l); else p.setString(i + 1, (String) v); }
        }

        static boolean same(ResultSet rs, Object[] expect) throws Exception {
            for (int i = 0; i < expect.length; i++) {
                Object v = expect[i];
                if (v instanceof Long l) { if (rs.getLong(i + 1) != l) return false; }
                else if (!v.equals(rs.getString(i + 1))) return false;
            }
            return true;
        }

        @Override void op(int thread, long seq) throws Exception {
            // planCardAccountUpdate: compare every edited field (Confirm action)
            int changed = 0;
            for (Object[] c : comparisons) if (!c[0].equals(c[1])) changed++;
            if (changed == 0) throw new IllegalStateException("no change");
            int slot = (int) (seq % CdBench.AcctState.PER_THREAD);
            int a = thread * CdBench.AcctState.PER_THREAD + slot;
            int s = CdBench.AcctState.toggles[thread][slot];
            String id = CdBench.AcctState.accountId(a); int custId = CdBench.AcctState.customerId(a);
            Object[] oa = acct[s].clone(), pa = acct[1 - s].clone(), oc = cust[s].clone(), pc = cust[1 - s].clone();
            oa[0] = id; pa[0] = id; oc[0] = (long) custId; pc[0] = (long) custId;
            try (Connection c = pool.getConnection()) {
                boolean fresh;
                try (PreparedStatement p = c.prepareStatement(SEL_A)) {
                    p.setString(1, id);
                    try (ResultSet rs = p.executeQuery()) { fresh = rs.next() && same(rs, oa); }
                }
                try (PreparedStatement p = c.prepareStatement(SEL_C)) {
                    p.setInt(1, custId);
                    try (ResultSet rs = p.executeQuery()) { fresh &= rs.next() && same(rs, oc); }
                }
                if (!fresh) { c.rollback(); throw new IllegalStateException("stale " + id); }
                try (PreparedStatement p = c.prepareStatement(UPD_A)) {
                    for (int i = 1; i < pa.length; i++) { Object v = pa[i]; if (v instanceof Long l) p.setLong(i, l); else p.setString(i, (String) v); }
                    p.setString(pa.length, id); p.executeUpdate();
                }
                try (PreparedStatement p = c.prepareStatement(UPD_C)) {
                    for (int i = 1; i < pc.length; i++) { Object v = pc[i]; if (v instanceof Long l) p.setLong(i, l); else p.setString(i, (String) v); }
                    p.setInt(pc.length, custId); p.executeUpdate();
                }
                c.commit();
            }
            CdBench.AcctState.toggles[thread][slot] ^= 1;
        }
    }
}
