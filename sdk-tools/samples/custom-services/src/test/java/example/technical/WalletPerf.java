package example.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import example.generated.ledger.model.LocalWallet;
import example.generated.ledger.model.TransferWalletRequest;
import java.math.BigDecimal;
import java.sql.*;
import java.util.List;
import java.util.Map;

/** Single-thread timing of ledger.transferWallet (generated, local H2) and a hand-written JDBC floor. Not a test. */
public final class WalletPerf {
    public static void main(String[] a) throws Exception {
        int warm = Integer.parseInt(a[1]), n = Integer.parseInt(a[2]);
        if (a[0].equals("floor")) { floor(warm, n); return; }
        if (a[0].equals("floor2")) { floor2(warm, n); return; }
        String url = "jdbc:h2:mem:walletperf;DB_CLOSE_DELAY=-1" + System.getProperty("wp.suffix", "");
        System.setProperty("spp.basic-ledger.datasource-url", url);
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        DefaultServiceContainer.getInstance().clear();
        var mapper = new ObjectMapper().findAndRegisterModules();
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, mapper, ignored -> null);
        GeneratedApplicationDeployment.install(runtime, "basicLedger");
        var repository = runtime.getRepository();
        DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> {
            for (String w : List.of("A", "B")) repository.insert("LocalWallet", w, new LocalWallet().wallet(w));
        }));
        runtime.getQuantumJournalStore().seedCurrentValue("$state", "LocalWallet.amount", "A", BigDecimal.TEN);
        runtime.getQuantumJournalStore().seedCurrentValue("$state", "LocalWallet.amount", "B", BigDecimal.ONE);
        Object[] reqs = new Object[warm + n];
        for (int i = 0; i < reqs.length; i++) {
            String from = i % 2 == 0 ? "A" : "B", to = i % 2 == 0 ? "B" : "A";
            reqs[i] = mapper.convertValue(Map.of("origin", Map.of("wallet", from), "destination", Map.of("wallet", to),
                    "transfer", Map.of("amount", 1)), TransferWalletRequest.class);
        }
        long t0 = 0; int bad = 0;
        for (int i = 0; i < reqs.length; i++) {
            if (i == warm) t0 = System.nanoTime();
            BusinessChecks.restoreScenarioResult(null);
            runtime.executeGeneratedService("ledger.transferWallet", reqs[i]);
            var r = BusinessChecks.scenarioResult();
            if (r != null && !r.passed()) bad++;
        }
        long dt = System.nanoTime() - t0;
        System.out.println("RESULT mode=" + a[0] + " n=" + n + " ns/op=" + (dt / n) + " failures=" + bad);
        System.exit(0);
    }

    /** Floor: lock 2 positions, 1 journal batch of 2 rows, 2 updates, commit. */
    static void floor(int warm, int n) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:wfloor;DB_CLOSE_DELAY=-1")) {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                s.execute("create table v(id varchar(64) primary key, val decimal(38,10) not null)");
                s.execute("create table j(id bigint primary key, obj varchar(64), delta decimal(38,10))");
                s.execute("insert into v values ('A',10),('B',1)");
                c.commit();
            }
            PreparedStatement lock = c.prepareStatement("select val from v where id=? for update");
            PreparedStatement ins = c.prepareStatement("insert into j values (?,?,?)");
            PreparedStatement upd = c.prepareStatement("update v set val=val+? where id=?");
            long t0 = 0, jid = 0;
            for (int i = 0; i < warm + n; i++) {
                if (i == warm) t0 = System.nanoTime();
                String from = i % 2 == 0 ? "A" : "B", to = i % 2 == 0 ? "B" : "A";
                lock.setString(1, "A"); try (var r = lock.executeQuery()) { r.next(); r.getBigDecimal(1); }
                lock.setString(1, "B"); try (var r = lock.executeQuery()) { r.next(); r.getBigDecimal(1); }
                ins.setLong(1, ++jid); ins.setString(2, from); ins.setBigDecimal(3, BigDecimal.ONE.negate()); ins.addBatch();
                ins.setLong(1, ++jid); ins.setString(2, to); ins.setBigDecimal(3, BigDecimal.ONE); ins.addBatch();
                ins.executeBatch();
                upd.setBigDecimal(1, BigDecimal.ONE.negate()); upd.setString(2, from); upd.executeUpdate();
                upd.setBigDecimal(1, BigDecimal.ONE); upd.setString(2, to); upd.executeUpdate();
                c.commit();
            }
            System.out.println("RESULT mode=floor n=" + n + " ns/op=" + ((System.nanoTime() - t0) / n));
        }
    }

    /** Floor 2: the same statements and tables as the generated runtime (journal PK (transaction_id, sequence_no), values PK (attribute, object)), hand-written. */
    static void floor2(int warm, int n) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:wfloor2;DB_CLOSE_DELAY=-1")) {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                s.execute("create table LOCAL_WALLETS (wallet varchar(50), spp_version bigint default 0 not null, primary key (wallet))");
                s.execute("create table transfer_journal (transaction_id varchar(128) not null, boundary_service_id varchar(512) not null, status varchar(32) not null, sequence_no integer not null, group_id varchar(256) not null, attribute_id varchar(512) not null, object_id varchar(512) not null, before_value decimal(38, 12) not null, delta_value decimal(38, 12) not null, after_value decimal(38, 12) not null, primary key (transaction_id, sequence_no))");
                s.execute("create table transfer_values (attribute_id varchar(512) not null, object_id varchar(512) not null, group_id varchar(256) not null, boundary_service_id varchar(512) not null, transaction_id varchar(128) not null, current_value decimal(38, 12) not null, primary key (attribute_id, object_id))");
                s.execute("insert into LOCAL_WALLETS values ('A',0),('B',0)");
                s.execute("insert into transfer_values values ('LocalWallet.amount','A','g','b','t',1000000000000),('LocalWallet.amount','B','g','b','t',1000000000000)");
                c.commit();
            }
            PreparedStatement w = c.prepareStatement("select p.* from LOCAL_WALLETS p where p.wallet = ? order by p.wallet for update");
            PreparedStatement lock = c.prepareStatement("select current_value from transfer_values where attribute_id = ? and object_id = ? for update");
            PreparedStatement ins = c.prepareStatement("insert into transfer_journal (transaction_id, boundary_service_id, status, sequence_no, group_id, attribute_id, object_id, before_value, delta_value, after_value) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
            PreparedStatement upd = c.prepareStatement("update transfer_values set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ? where attribute_id = ? and object_id = ? and current_value = ? and ? >= ?");
            long t0 = 0; BigDecimal big = new BigDecimal("1000000000000");
            for (int i = 0; i < warm + n; i++) {
                if (i == warm) t0 = System.nanoTime();
                String from = i % 2 == 0 ? "A" : "B", to = i % 2 == 0 ? "B" : "A";
                String tx = java.util.UUID.randomUUID().toString();
                for (String x : new String[]{to, from}) { w.setString(1, x); try (var r = w.executeQuery()) { r.next(); r.getString(1); r.getLong(2); } }
                BigDecimal fv, tv;
                lock.setString(1, "LocalWallet.amount"); lock.setString(2, to); try (var r = lock.executeQuery()) { r.next(); tv = r.getBigDecimal(1); }
                lock.setString(1, "LocalWallet.amount"); lock.setString(2, from); try (var r = lock.executeQuery()) { r.next(); fv = r.getBigDecimal(1); }
                for (int k = 0; k < 2; k++) {
                    String obj = k == 0 ? from : to; BigDecimal before = k == 0 ? fv : tv, delta = k == 0 ? BigDecimal.ONE.negate() : BigDecimal.ONE;
                    ins.setString(1, tx); ins.setString(2, "ledgerResource"); ins.setString(3, "PENDING"); ins.setInt(4, k); ins.setString(5, "moveWallet");
                    ins.setString(6, "LocalWallet.amount"); ins.setString(7, obj); ins.setBigDecimal(8, before); ins.setBigDecimal(9, delta); ins.setBigDecimal(10, before.add(delta)); ins.addBatch();
                }
                ins.executeBatch();
                for (int k = 0; k < 2; k++) {
                    String obj = k == 0 ? from : to; BigDecimal before = k == 0 ? fv : tv, delta = k == 0 ? BigDecimal.ONE.negate() : BigDecimal.ONE;
                    upd.setString(1, "moveWallet"); upd.setString(2, "ledgerResource"); upd.setString(3, tx); upd.setBigDecimal(4, before.add(delta));
                    upd.setString(5, "LocalWallet.amount"); upd.setString(6, obj); upd.setBigDecimal(7, before); upd.setBigDecimal(8, before.add(delta)); upd.setBigDecimal(9, BigDecimal.ZERO);
                    upd.executeUpdate();
                }
                c.commit();
            }
            System.out.println("RESULT mode=floor2 n=" + n + " ns/op=" + ((System.nanoTime() - t0) / n));
        }
    }
}
