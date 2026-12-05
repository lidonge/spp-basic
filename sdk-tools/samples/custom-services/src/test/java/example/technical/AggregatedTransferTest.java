package example.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.repository.CompositeObjectId;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.TransactionMode;
import example.generated.positions.model.DistributeHoldsRequest;
import example.generated.positions.model.FundNewHoldRequest;
import example.generated.positions.model.Hold;
import example.generated.positions.model.HoldFunding;
import example.generated.positions.model.Position;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AggregatedTransferTest {
    @Test public void generatedQuantumUpdateNetsScalarCollectionAndAssociatedPositions() throws Exception {
        String url = "jdbc:h2:mem:aggregated_transfer_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        String property = "spp.basic-ledger.datasource-url";
        String previous = System.getProperty(property, url);
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        var container = DefaultServiceContainer.getInstance();
        container.clear();
        try {
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source,
                    new ObjectMapper().findAndRegisterModules(), ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "basicLedger");
            var journal = runtime.getQuantumJournalStore();
            seed(journal, "Position.outstanding", key("A"), "2");
            seed(journal, "Position.outstanding", key("B"), "0");
            seed(journal, "Hold.reserved", "H1", "4");
            seed(journal, "Hold.reserved", "H2", "4");
            seed(journal, "Hold.reserved", "H3", "4");
            seed(journal, "Hold.reserved", "SKIP", "4");
            var request = new DistributeHoldsRequest();
            request.setPosition(position("A"));
            request.setHolds(new ArrayList<>(List.of(
                    hold("H1", "B", 3),
                    hold("H2", "A", 2),
                    hold("H3", "B", 1),
                    hold("SKIP", "B", 0))));
            runtime.executeGeneratedService("positions.distributeHolds", request);
            expect(journal, "Position.outstanding", key("A"), "4");
            expect(journal, "Position.outstanding", key("B"), "4");
            expect(journal, "Hold.reserved", "H1", "1");
            expect(journal, "Hold.reserved", "H2", "2");
            expect(journal, "Hold.reserved", "H3", "3");
            expect(journal, "Hold.reserved", "SKIP", "4");
            assertEquals(0, request.getPosition().getOutstanding().compareTo(new BigDecimal("4")));
            assertEquals(0, request.getHolds().get(1).getReceive().getOutstanding().compareTo(new BigDecimal("4")));
            var records = com.servpp.service.transaction.QuantumConservationParticipant.getRecords(
                    com.servpp.service.transaction.DefaultTransactionManager.getLastContext());
            assertEquals(5, records.size());
            assertEquals(1, records.stream().map(record -> record.getGroupId()).distinct().count());
            assertEquals(0, records.stream().map(record -> record.getDeltaValue())
                    .reduce(BigDecimal.ZERO, BigDecimal::add).signum());

            request.setHolds(new ArrayList<>(List.of(hold("SKIP", "B", 0))));
            runtime.executeGeneratedService("positions.distributeHolds", request);
            expect(journal, "Position.outstanding", key("A"), "4");
            expect(journal, "Hold.reserved", "SKIP", "4");

            var funding = new example.generated.positions.model.FundExistingHoldsRequest();
            funding.setPosition(position("A"));
            funding.setHoldPayout(new example.generated.positions.model.HoldPayout().minimumAvailable(BigDecimal.ZERO));
            funding.setHolds(new ArrayList<>(List.of(hold("H1", "B", 2), hold("H2", "A", 1))));
            runtime.executeGeneratedService("positions.fundExistingHolds", funding);
            expect(journal, "Position.outstanding", key("A"), "1");
            expect(journal, "Hold.reserved", "H1", "3");
            expect(journal, "Hold.reserved", "H2", "3");
        } finally {
            container.clear();
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    @Test public void generatedInsertAndFirstFundingShareOneJdbcCommit() throws Exception {
        String url = "jdbc:h2:mem:new_hold_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        String property = "spp.basic-ledger.datasource-url";
        String previous = System.getProperty(property, url);
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        var container = DefaultServiceContainer.getInstance();
        container.clear();
        try {
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source,
                    new ObjectMapper().findAndRegisterModules(), ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "basicLedger");
            var repository = runtime.getRepository();
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(
                    () -> repository.insert("Position", key("A"), position("A").outstanding(BigDecimal.TEN))));
            var journal = runtime.getQuantumJournalStore();

            var accepted = funding(4);
            runtime.executeGeneratedService("positions.fundNewHold", accepted);
            var row = accepted.getHolds().getFirst();
            assertTrue(row.getCode().startsWith("HOLD-"));
            expect(journal, "Position.outstanding", key("A"), "6");
            expect(journal, "Hold.reserved", row.getCode(), "4");
            var snapshots = runtime.getSnapshotStore();
            var saved = snapshots.find("Hold", row.getCode()).orElseThrow();
            var stored = new ObjectMapper().readTree(saved.payloadJson());
            assertEquals(0, stored.path("amount").decimalValue().compareTo(new BigDecimal("4")));

            runtime.executeGeneratedService("positions.fundNewHold", funding(7));
            assertEquals("QUANTUM_BOUND_REJECTED", BusinessChecks.scenarioResult().code());
            expect(journal, "Position.outstanding", key("A"), "6");
            assertEquals(1, snapshots.findCurrentByType("Hold").size());
            assertEquals(1, journal.findCurrentValues().stream().filter(value -> value.attributeId().equals("Hold.reserved")).count());
        } finally {
            container.clear();
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    private static FundNewHoldRequest funding(int amount) {
        var request = new FundNewHoldRequest();
        request.setPosition(position("A"));
        request.setHoldFunding(new HoldFunding().amount(BigDecimal.valueOf(amount)));
        request.setHolds(new ArrayList<>());
        return request;
    }

    private static Position position(String account) {
        return new Position().account(account).currency("UNIT");
    }

    private static Hold hold(String code, String receiver, int amount) {
        return new Hold().code(code).receive(position(receiver)).amount(BigDecimal.valueOf(amount));
    }

    private static String key(String account) {
        return CompositeObjectId.encode(List.of(account, "UNIT"));
    }

    private static void seed(JdbcQuantumJournalStore journal, String attribute, String key, String value) {
        journal.seedCurrentValue("$state", attribute, key, new BigDecimal(value));
    }

    private static void expect(JdbcQuantumJournalStore journal, String attribute, String key, String value) {
        assertEquals(attribute + "/" + key, 0,
                journal.findCurrentValue(attribute, key).orElseThrow().compareTo(new BigDecimal(value)));
    }
}
