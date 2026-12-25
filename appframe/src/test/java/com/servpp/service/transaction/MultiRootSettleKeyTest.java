package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Operation;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.Test;

/**
 * Several root transaction contexts of one request share the request's serial number. Each root settles its own
 * boundary, so each needs its own settlement key: a shared key makes the second settlement look like a replay of the
 * first, and the same request repeated must still derive the same keys, in the same order.
 */
public class MultiRootSettleKeyTest {
    private static final QuantumDefinition DEFINITION = new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000000", 0);
    private static final Map<String, QuantumDefinition> DEFINITIONS = Map.of("Account.balance", DEFINITION);

    private static class Recording implements QuantumSettlementService {
        final List<SettlementCommand> commands = new ArrayList<>();
        public String name() { return "fake"; }
        public Set<Capability> capabilities() { return EnumSet.of(Capability.ONE_PHASE, Capability.PROVISIONING); }
        public SettlementResponse settle(SettlementCommand command) { return answer(command, Operation.SETTLE); }
        public SettlementResponse reverse(SettlementCommand command) { return answer(command, Operation.REVERSE); }
        public SettlementResponse query(SettlementKey key) { throw new UnsupportedOperationException(); }
        public ProvisionResponse provision(ProvisionCommand command) {
            return new ProvisionResponse(command.key(), command.definition(), command.expectedPhysicalInitialValue(), Outcome.SUCCESS);
        }
        private SettlementResponse answer(SettlementCommand command, Operation operation) {
            commands.add(command);
            return new SettlementResponse(command.key(), command.originalRequestKey(), operation, Outcome.SUCCESS,
                    Optional.of("receipt"), Optional.empty());
        }
    }

    private static QuantumEntanglementBoundary boundary(String from, String to, String amount) {
        QuantumEntanglementBoundary boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
        BigDecimal change = new BigDecimal(amount), before = new BigDecimal("100");
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", from, before, change.negate(), before.subtract(change)));
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", to, before, change, before.add(change)));
        return boundary;
    }

    private static List<SettlementKey> run(String serial) {
        Recording service = new Recording();
        var adapter = new SettlementQuantumAccessAdapter(service, "commerce", DEFINITIONS, 0);
        BusinessTraceContext.execute(serial, () -> {
            var first = new TransactionContext(Map.of("accounting", TransactionMode.QUANTUM));
            var second = new TransactionContext(Map.of("accounting", TransactionMode.QUANTUM));
            adapter.commit(first, boundary("A", "B", "10"));
            adapter.commit(second, boundary("C", "D", "7"));
            return null;
        });
        return service.commands.stream().map(SettlementCommand::key).toList();
    }

    /** Red: both roots settle under ("commerce", "REQ-1"). */
    @Test public void twoRootsOfOneRequestSettleUnderDifferentKeys() {
        List<SettlementKey> keys = run("REQ-1");
        assertEquals(2, keys.size());
        assertNotEquals("the second root's settlement carries the first root's key", keys.get(0), keys.get(1));
    }

    /** Guard (green before and after): a repeated request derives the same keys, so a retry stays idempotent. */
    @Test public void aRepeatedRequestDerivesTheSameKeysInTheSameOrder() {
        assertEquals(run("REQ-2"), run("REQ-2"));
    }

    /** Guard (green before and after): another request never shares a key. */
    @Test public void differentRequestsNeverShareAKey() {
        List<SettlementKey> one = run("REQ-3"), other = run("REQ-4");
        for (SettlementKey key : one) assertEquals(false, other.contains(key));
    }
}
