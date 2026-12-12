package example.technical;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.*;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.*;
import example.generated.ledger.model.*;
import java.math.BigDecimal;
import java.util.*;
public final class StraightPerf {
    public static void main(String[] a) throws Exception {
        int warm = Integer.parseInt(a[1]), n = Integer.parseInt(a[2]);
        String url = "jdbc:h2:mem:walletsl;DB_CLOSE_DELAY=-1";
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
        var straight = new StraightLineTransferWallet(((com.servpp.service.transaction.JdbcQuantumJournalStore) runtime.getQuantumJournalStore()).getDataSource());
        Object[] reqs = new Object[warm + n];
        for (int i = 0; i < reqs.length; i++) {
            String from = i % 2 == 0 ? "A" : "B", to = i % 2 == 0 ? "B" : "A";
            reqs[i] = mapper.convertValue(Map.of("origin", Map.of("wallet", from), "destination", Map.of("wallet", to), "transfer", Map.of("amount", 1)), TransferWalletRequest.class);
        }
        long t0 = 0; int bad = 0;
        for (int i = 0; i < reqs.length; i++) {
            if (i == warm) t0 = System.nanoTime();
            if (a[0].equals("straight")) straight.execute((TransferWalletRequest) reqs[i]);
            else runtime.executeGeneratedService("ledger.transferWallet", reqs[i]);
            var r = BusinessChecks.scenarioResult(); if (r != null && !r.passed()) bad++;
        }
        System.out.println("RESULT mode=" + a[0] + " n=" + n + " ns/op=" + ((System.nanoTime() - t0) / n) + " failures=" + bad);
        System.exit(0);
    }
}
