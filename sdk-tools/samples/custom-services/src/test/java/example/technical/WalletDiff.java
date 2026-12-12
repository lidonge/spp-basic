package example.technical;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.*;
import example.generated.ledger.model.LocalWallet;
import example.generated.ledger.model.TransferWalletRequest;
import java.math.BigDecimal;
import java.util.*;

/** Difftest driver: valid and rejected wallet transfers; prints outcomes, journal (without tx ids) and values. */
public final class WalletDiff {
    public static void main(String[] a) throws Exception {
        String url = "jdbc:h2:mem:walletdiff;DB_CLOSE_DELAY=-1";
        System.setProperty("spp.basic-ledger.datasource-url", url);
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        DefaultServiceContainer.getInstance().clear();
        var mapper = new ObjectMapper().findAndRegisterModules();
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, mapper, ignored -> null);
        GeneratedApplicationDeployment.install(runtime, "basicLedger");
        var repository = runtime.getRepository();
        DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> {
            for (String w : List.of("A", "B", "C")) repository.insert("LocalWallet", w, new LocalWallet().wallet(w));
        }));
        runtime.getQuantumJournalStore().seedCurrentValue("$state", "LocalWallet.amount", "A", BigDecimal.TEN);
        runtime.getQuantumJournalStore().seedCurrentValue("$state", "LocalWallet.amount", "B", BigDecimal.ONE);
        runtime.getQuantumJournalStore().seedCurrentValue("$state", "LocalWallet.amount", "C", new BigDecimal("4"));
        var straight = new StraightLineTransferWallet(((com.servpp.service.transaction.JdbcQuantumJournalStore) runtime.getQuantumJournalStore()).getDataSource());
        String[] from = {"A","B","A","C","B","A","C","Z","A","B"};
        String[] to   = {"B","A","C","A","C","A","B","A","Q","B"};
        int[] amt     = {1, 1, 20, 3, 9, 1, 0, 1, 1, 2};
        String[] x = {};
        for (int i = 0; i < 300; i++) {
            int k = i % from.length;
            Object req = mapper.convertValue(Map.of("origin", Map.of("wallet", from[k]), "destination", Map.of("wallet", to[k]),
                    "transfer", Map.of("amount", amt[k])), TransferWalletRequest.class);
            BusinessChecks.restoreScenarioResult(null);
            String err = "";
            try { if (a.length > 0) straight.execute((TransferWalletRequest) req); else runtime.executeGeneratedService("ledger.transferWallet", req); } catch (RuntimeException e) { err = e.getClass().getSimpleName() + ":" + e.getMessage(); }
            var r = BusinessChecks.scenarioResult();
            System.out.println("REQ " + i + " " + from[k] + "->" + to[k] + ":" + amt[k] + " " + (r == null ? "null" : r.passed() + "/" + r.code()) + " " + err);
        }
        for (var e : runtime.getQuantumJournalStore().findAll())
            System.out.println("J " + e.getSequence() + " " + e.getStatus() + " " + e.getGroupId() + " " + e.getAttributeId() + " " + e.getObjectId() + " " + e.getBeforeValue().stripTrailingZeros() + " " + e.getDeltaValue().stripTrailingZeros() + " " + e.getAfterValue().stripTrailingZeros());
        var vals = new ArrayList<>(runtime.getQuantumJournalStore().findCurrentValues());
        vals.sort(Comparator.comparing(QuantumAttributeValue::objectId));
        for (var v : vals) System.out.println("V " + v.attributeId() + " " + v.objectId() + " " + v.currentValue().stripTrailingZeros());
        System.exit(0);
    }
}
