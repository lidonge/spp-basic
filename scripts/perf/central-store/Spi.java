package cqs;

import com.servpp.service.quantum.settlement.LogicalQuantumKey;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumMutation;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import javax.sql.DataSource;

/**
 * Settlement SPI workload: the same transfer commands as the floor, through a central store edition.
 * impl=spi edition=standard|pro : in-process (JournalQuantumSettlement / GroupCommitQuantumSettlement)
 * impl=remote edition=...       : over HTTP to the central quantum service in another JVM (see Remote)
 */
public class Spi implements Bench.Workload {
    static final QuantumDefinition LONG = new QuantumDefinition(QuantumDefinition.NumberType.LONG,
            Long.toString(Long.MIN_VALUE), Long.toString(Long.MAX_VALUE), 0);
    static final String NS = "bench";
    final String url = Bench.arg("url", "jdbc:h2:mem:floor;DB_CLOSE_DELAY=-1");
    final int legs = Bench.iarg("legs", 2), accounts = Bench.iarg("accounts", 10000);
    final boolean hot = Bench.arg("dist", "spread").equals("hot");
    final String edition = Bench.arg("edition", "standard");
    final DataSource ds;
    final Bench.Floor seeder = new Bench.Floor();   // same tables, same seed, same conservation check
    QuantumSettlementService service;
    long run = System.nanoTime();

    public Spi() {
        DataSource raw = Bench.rawDataSource(url);
        var hikari = new com.zaxxer.hikari.HikariConfig();
        hikari.setDataSource(raw);
        hikari.setMaximumPoolSize(Integer.parseInt(Bench.arg("poolSize", "96")));
        hikari.setMinimumIdle(0);
        ds = new com.zaxxer.hikari.HikariDataSource(hikari);
    }

    public String name() {
        return getClass().getSimpleName().toLowerCase() + "-" + edition + "\t" + (url.startsWith("jdbc:h2") ? "h2" : "pg")
                + "\tlegs=" + legs + "\t" + (hot ? "hot" : "spread");
    }

    QuantumSettlementService create() {
        if (!edition.equals("standard")) {
            // A closed edition on the classpath (e.g. spp-central-store-pro): same constructor shape as the standard store.
            try {
                return (QuantumSettlementService) Class.forName(Bench.arg("editionClass", "com.servpp.pro.quantum.GroupCommitQuantumSettlement"))
                        .getConstructor(String.class, DataSource.class, String.class, String.class)
                        .newInstance("central", ds, Bench.Floor.J, Bench.Floor.P);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("edition " + edition + " is not on the classpath", e);
            }
        }
        return new com.servpp.service.transaction.JournalQuantumSettlement("central",
                new com.servpp.service.transaction.JdbcQuantumJournalStore(ds, Bench.Floor.J, Bench.Floor.P));
    }

    public void reset() throws Exception {
        if (service instanceof AutoCloseable c) c.close();
        seeder.reset();
        service = create();
        run = System.nanoTime();
    }

    static SettlementCommand command(String requestKey, int legs, int acct, int leg) {
        List<QuantumMutation> mutations = new ArrayList<>(legs);
        for (int j = 0; j < legs / 2; j++) {
            mutations.add(new QuantumMutation(new LogicalQuantumKey(NS, "Account.q" + j, "A" + acct), LONG, "-1"));
            mutations.add(new QuantumMutation(new LogicalQuantumKey(NS, "Leg.q" + j, "L" + leg), LONG, "1"));
        }
        return new SettlementCommand(new SettlementKey(NS, requestKey), Optional.empty(), "ledger",
                legs == 2 ? SettlementCommand.AtomicGroupShape.NONE : SettlementCommand.AtomicGroupShape.NETTED, mutations);
    }

    public Bench.Op op(int thread, int callers) {
        SplittableRandom rnd = new SplittableRandom(thread * 7919L + 1);
        return seq -> {
            int acct = hot ? 0 : rnd.nextInt(accounts), leg = hot ? 0 : rnd.nextInt(accounts);
            SettlementResponse answer = service.settle(command(run + "-" + thread + "-" + seq, legs, acct, leg));
            if (answer.outcome() != SettlementResponse.Outcome.SUCCESS) throw new IllegalStateException(answer.toString());
        };
    }

    public void closeThread(int thread) { }

    public String verify() throws Exception {
        String result = seeder.verify();
        try {
            long[] s = (long[]) service.getClass().getMethod("statistics").invoke(service);
            result += " batches=" + s[0] + " commands=" + s[1];
        } catch (ReflectiveOperationException noStatistics) { }
        return result;
    }
}
