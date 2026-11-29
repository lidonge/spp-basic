package com.servpp.service.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.LogicalQuantumProvisioningRequest;
import com.servpp.service.transaction.LogicalQuantumProvisioningResponse;
import com.servpp.service.transaction.LogicalQuantumServiceClient;
import com.servpp.service.transaction.LogicalQuantumServiceCommand;
import com.servpp.service.transaction.LogicalQuantumServiceResponse;
import com.servpp.service.transaction.LogicalQuantumValueResponse;
import com.servpp.service.transaction.LogicalQuantumCapabilities;
import com.servpp.service.transaction.QServiceQuantumFactLedger;
import com.servpp.service.transaction.QServiceQuantumSettlement;
import com.servpp.service.transaction.SettlementQuantumAccessAdapter;
import com.servpp.service.transaction.TransactionMode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

/**
 * Quantum facts of a repository object live in a QService: the position is opened by an idempotent provisioning
 * where the owning object is created (after its owner committed, replayable), and a read hydrates the committed
 * value from the service. The application writes no provisioning code.
 */
public class QServiceQuantumFactsTest {
    public static class Account {
        public BigDecimal balance = BigDecimal.ZERO;
        public BigDecimal getBalance() { return balance; }
        public void setBalance(BigDecimal balance) { this.balance = balance; }
    }

    /** A QService double: provisioning opens a quantum, reads return what it holds. */
    private static final class Service implements LogicalQuantumServiceClient {
        final Map<String, BigDecimal> values = new LinkedHashMap<>();
        final List<String> provisioned = new ArrayList<>();
        boolean offline;

        @Override public LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
            throw new AssertionError("no settlement in this test");
        }
        @Override public LogicalQuantumCapabilities capabilities() {
            return new LogicalQuantumCapabilities(List.of("ONE_PHASE", "PROVISIONING", "COMMITTED_READ"),
                    LogicalQuantumCapabilities.CONTRACT);
        }
        @Override public LogicalQuantumValueResponse read(LogicalQuantumServiceCommand.LogicalKey key) {
            if (offline) throw new IllegalStateException("service offline");
            BigDecimal value = values.get(key.attributeId() + "/" + key.objectId());
            return value == null ? null : new LogicalQuantumValueResponse(key, value.toPlainString(),
                    value.movePointRight(2).toBigInteger().toString(), List.of("a", "b", "c"), 3);
        }
        LogicalQuantumProvisioningResponse provision(LogicalQuantumProvisioningRequest request) {
            if (offline) throw new IllegalStateException("service offline");
            provisioned.add(request.logicalKey().attributeId() + "/" + request.logicalKey().objectId());
            values.putIfAbsent(request.logicalKey().attributeId() + "/" + request.logicalKey().objectId(),
                    new BigDecimal(request.expectedPhysicalInitialValue()).movePointLeft(2));
            return new LogicalQuantumProvisioningResponse(request.logicalKey(), 1, request.definition(),
                    request.expectedPhysicalInitialValue());
        }
    }

    private static JdbcDataSource source() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:qsfacts_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return source;
    }

    private static JdbcObjectRepository repository(JdbcDataSource owner, Service service) {
        var mapper = new ObjectMapper();
        var definition = new QuantumDefinition(QuantumDefinition.NumberType.LONG, "-1000000", "1000000", 2);
        var adapter = new SettlementQuantumAccessAdapter(
                new QServiceQuantumSettlement("q", service, service::provision), "bank",
                Map.of("Account.balance", definition));
        var repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(owner, value -> {
            try { return mapper.writeValueAsString(value); }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        }), mapper);
        repository.useQuantumFacts(new QServiceQuantumFactLedger(adapter), List.of("Account.balance"));
        return repository;
    }

    private static void transaction(JdbcObjectRepository repository, Runnable action) {
        DeclaredTransactionContext.execute(TransactionMode.SAGA, () -> repository.executeInTransaction(action));
    }

    @Test
    public void aNewObjectOpensItsPositionAfterItsOwnerCommittedAndReadsComeFromTheService() {
        var service = new Service();
        var repository = repository(source(), service);

        transaction(repository, () -> {
            repository.insert("Account", "A-1", new Account());
            assertTrue("never before the owner committed", service.provisioned.isEmpty());
        });

        assertEquals(List.of("Account.balance/A-1"), service.provisioned);
        service.values.put("Account.balance/A-1", new BigDecimal("12.34"));   // traded in the service
        assertEquals(new BigDecimal("12.34"), repository.require("Account", "A-1", Account.class).balance);
    }

    @Test
    public void aRolledBackOwnerNeverOpensAPosition() {
        var service = new Service();
        var repository = repository(source(), service);

        assertThrows(IllegalStateException.class, () -> transaction(repository, () -> {
            repository.insert("Account", "A-2", new Account());
            throw new IllegalStateException("later statement failed");
        }));

        assertTrue(service.provisioned.isEmpty());
        assertTrue(repository.find("Account", "A-2").isEmpty());
    }

    @Test
    public void anOutageLeavesADurableTaskThatTheNextRecoveryRepeatsIdempotently() {
        var service = new Service();
        var repository = repository(source(), service);
        service.offline = true;

        assertThrows(RuntimeException.class, () -> transaction(repository, () ->
                repository.insert("Account", "A-3", new Account())));
        assertTrue(service.values.isEmpty());

        service.offline = false;
        repository.recoverQuantumOpenings();
        repository.recoverQuantumOpenings();
        assertEquals(List.of("Account.balance/A-3"), service.provisioned);
        assertEquals(BigDecimal.ZERO.setScale(0), repository.require("Account", "A-3", Account.class).balance.stripTrailingZeros()
                .setScale(0));
    }
}
