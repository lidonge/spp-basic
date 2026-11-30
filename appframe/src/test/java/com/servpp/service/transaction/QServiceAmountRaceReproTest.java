package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;

import com.servpp.service.quantum.settlement.QuantumDefinition;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assume;
import org.junit.Test;

/**
 * Reproduces the composed-mode race of a balance-dependent amount ("withdraw 50% of the balance"):
 * the amount is computed client-side from a committed read, then sent in a later command, so two
 * concurrent withdrawals both see 100 and both move 50. Serialized the account must end at 25.
 *
 * <p>Known to FAIL (actual 0) until the amount expression is shipped to QService and evaluated inside
 * the locked step (milestone 2, docs/server-side-amount.md). Not run by default; run it with
 * {@code -Dspp.race.repro=true} to see the failure.
 */
public class QServiceAmountRaceReproTest {
    private static final QuantumDefinition DEFINITION =
            new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000000", 2);
    private static final Map<String, QuantumDefinition> DEFINITIONS =
            Map.of("Account.balance", DEFINITION, "Bank.balance", DEFINITION);

    /** A QService double that serializes commands the way the service does and holds the real positions. */
    private static final class Service implements LogicalQuantumServiceClient {
        final java.util.Map<String, BigDecimal> values = new java.util.LinkedHashMap<>();

        @Override public synchronized LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
            for (var mutation : command.mutations()) {
                values.merge(mutation.logicalKey().attributeId() + "/" + mutation.logicalKey().objectId(),
                        new BigDecimal(mutation.delta()), BigDecimal::add);
            }
            return new LogicalQuantumServiceResponse(command.namespace(), command.requestKey(), null,
                    new LogicalQuantumServiceResponse.BoundaryResponse(1, null, command.operation(),
                            LogicalQuantumServiceResponse.Outcome.SUCCESS), null, null);
        }

        @Override public LogicalQuantumCapabilities capabilities() {
            return new LogicalQuantumCapabilities(List.of("ONE_PHASE", "COMMITTED_READ"), LogicalQuantumCapabilities.CONTRACT);
        }

        @Override public synchronized LogicalQuantumValueResponse read(LogicalQuantumServiceCommand.LogicalKey key) {
            BigDecimal value = values.get(key.attributeId() + "/" + key.objectId());
            return value == null ? null : new LogicalQuantumValueResponse(key, value.toPlainString(),
                    value.movePointRight(2).toBigInteger().toString(), List.of("a", "b", "c"), 3);
        }
    }

    @Test
    public void twoConcurrentHalfBalanceWithdrawalsSerializeToAQuarter() throws Exception {
        Assume.assumeTrue("known failing until milestone 2; run with -Dspp.race.repro=true",
                Boolean.getBoolean("spp.race.repro"));
        Service service = new Service();
        service.values.put("Account.balance/A", new BigDecimal("100"));
        service.values.put("Bank.balance/B", BigDecimal.ZERO);
        var adapter = new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q", service, request -> {
            throw new AssertionError("no provisioning");
        }), "commerce", DEFINITIONS);
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final int n = i;
            Thread thread = new Thread(() -> {
                try {
                    // read-then-transfer: what the composed deployment does for a balance-dependent amount
                    BigDecimal balance = adapter.readCommitted("Account.balance", "A").orElseThrow();
                    BigDecimal amount = balance.multiply(new BigDecimal("0.5"));
                    bothHaveRead.await();
                    var boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
                    boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", "A", balance, amount.negate(),
                            balance.subtract(amount)));
                    boundary.addRecord(new QuantumConservationRecord("g", "Bank.balance", "B", BigDecimal.ZERO, amount, amount));
                    adapter.commit(BusinessTraceContext.execute("TRACE-" + n,
                            () -> new TransactionContext(Map.of("q", TransactionMode.QUANTUM))), boundary);
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) thread.join();
        if (failure.get() != null) throw new AssertionError(failure.get());

        assertEquals("serialized: 100 -> 50 -> 25", "25", service.values.get("Account.balance/A").stripTrailingZeros().toPlainString());
    }
}
