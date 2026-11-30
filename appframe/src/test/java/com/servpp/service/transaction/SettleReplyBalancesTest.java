package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.servpp.service.quantum.settlement.LogicalQuantumKey;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Test;

/**
 * The settle reply returns the post-settlement balance of each touched position; the pre-settlement
 * balance is post minus the net delta of the command. Neither costs a read.
 */
public class SettleReplyBalancesTest {
    private static final QuantumDefinition DEFINITION =
            new QuantumDefinition(QuantumDefinition.NumberType.LONG, "-1000000", "1000000", 2);
    private static final Map<String, QuantumDefinition> DEFINITIONS =
            Map.of("Account.balance", DEFINITION, "Order.balance", DEFINITION);
    private static final LogicalQuantumKey A = new LogicalQuantumKey("commerce", "Account.balance", "A");
    private static final LogicalQuantumKey B = new LogicalQuantumKey("commerce", "Account.balance", "B");

    /** A QService double holding real positions: it applies the deltas and answers like the service. */
    private static final class Service implements LogicalQuantumServiceClient {
        final List<String> capabilities;
        final Map<String, BigDecimal> values = new LinkedHashMap<>();
        int commands;
        int reads;
        boolean withheld;

        Service(String... capabilities) { this.capabilities = List.of(capabilities); }

        @Override public LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
            commands++;
            List<LogicalQuantumServiceResponse.Balance> balances = new ArrayList<>();
            for (var mutation : command.mutations()) {
                String id = mutation.logicalKey().attributeId() + "/" + mutation.logicalKey().objectId();
                BigDecimal change = new BigDecimal(mutation.delta());
                if (command.operation() == LogicalQuantumServiceCommand.Operation.REVERSE_ENTANGLE) change = change.negate();
                BigDecimal after = values.getOrDefault(id, BigDecimal.ZERO).add(change);
                values.put(id, after);
                if (command.returnBalances() != null && !withheld)
                    balances.add(new LogicalQuantumServiceResponse.Balance(mutation.logicalKey(), after.toPlainString()));
            }
            return new LogicalQuantumServiceResponse(command.namespace(), command.requestKey(), command.originalRequestKey(),
                    new LogicalQuantumServiceResponse.BoundaryResponse(7, null, command.operation(),
                            LogicalQuantumServiceResponse.Outcome.SUCCESS),
                    null, null, command.returnBalances() == null ? null : balances);
        }

        @Override public LogicalQuantumCapabilities capabilities() {
            return new LogicalQuantumCapabilities(capabilities, LogicalQuantumCapabilities.CONTRACT);
        }

        @Override public LogicalQuantumValueResponse read(LogicalQuantumServiceCommand.LogicalKey key) {
            reads++;
            BigDecimal value = values.get(key.attributeId() + "/" + key.objectId());
            return value == null ? null : new LogicalQuantumValueResponse(key, value.toPlainString(),
                    value.movePointRight(2).toBigInteger().toString(), List.of("a", "b", "c"), 3);
        }
    }

    @After
    public void clear() {
        DefaultTransactionManager.clearLastContext();
    }

    private static SettlementQuantumAccessAdapter adapter(Service client) {
        var adapter = new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q", client, request -> {
            throw new AssertionError("no provisioning");
        }), "commerce", DEFINITIONS);
        // the composed runtime discovers the capabilities when it builds the fact ledger, before any command
        adapter.supportsSettleBalances();
        return adapter;
    }

    private static QuantumConservationRecord leg(String object, String delta) {
        BigDecimal change = new BigDecimal(delta);
        BigDecimal before = new BigDecimal("100");
        return new QuantumConservationRecord("g", "Account.balance", object, before, change, before.add(change));
    }

    private static QuantumEntanglementBoundary boundary(QuantumConservationRecord... records) {
        var boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
        for (var record : records) boundary.addRecord(record);
        return boundary;
    }

    private static TransactionContext context() throws Exception {
        TransactionContext context = BusinessTraceContext.execute("TRACE-1",
                () -> new TransactionContext(Map.of("q", TransactionMode.QUANTUM)));
        Field field = DefaultTransactionManager.class.getDeclaredField("LAST_CONTEXT");
        field.setAccessible(true);
        @SuppressWarnings("unchecked") ThreadLocal<TransactionContext> last = (ThreadLocal<TransactionContext>) field.get(null);
        last.set(context);
        return context;
    }

    private static SettledBalances settled(TransactionContext context) {
        return context.getAttribute(SettledBalances.ATTRIBUTE);
    }

    private static Service funded(String... capabilities) {
        Service service = new Service(capabilities);
        service.values.put("Account.balance/A", new BigDecimal("100"));
        service.values.put("Account.balance/B", new BigDecimal("5"));
        return service;
    }

    @Test
    public void preIsPostMinusTheNetDeltaOfAllLegsOnThePosition() throws Exception {
        var service = funded("ONE_PHASE", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES");
        var context = context();
        // A is debited by two legs (-30, -20: net -50); B is credited by both (+30, +20)
        adapter(service).commit(context, boundary(leg("A", "-30"), leg("B", "30"), leg("A", "-20"), leg("B", "20")));

        assertEquals(new BigDecimal("50"), settled(context).after(A).orElseThrow());
        assertEquals(new BigDecimal("100"), settled(context).before(A).orElseThrow());
        assertEquals(new BigDecimal("55"), settled(context).after(B).orElseThrow());
        assertEquals(new BigDecimal("5"), settled(context).before(B).orElseThrow());
        assertEquals(1, service.commands);
        assertEquals(0, service.reads);
    }

    @Test
    public void aLegPairThatNetsToZeroIsNotTouchedAndIsLeftToTheRead() throws Exception {
        var service = funded("ONE_PHASE", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES");
        var context = context();
        var third = new QuantumConservationRecord("g", "Account.balance", "C", BigDecimal.ZERO,
                new BigDecimal("3"), new BigDecimal("3"));
        var back = new QuantumConservationRecord("g", "Account.balance", "C", BigDecimal.ZERO,
                new BigDecimal("-3"), new BigDecimal("-3"));
        adapter(service).commit(context, boundary(leg("A", "-10"), leg("B", "10"), third, back));

        assertTrue(settled(context).after(new LogicalQuantumKey("commerce", "Account.balance", "C")).isEmpty());
    }

    @Test
    public void aReversalAppliesTheNegationOfTheForwardDeltas() throws Exception {
        var service = funded("ONE_PHASE", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES");
        var adapter = adapter(service);
        var boundary = boundary(leg("A", "-30"), leg("B", "30"));
        adapter.commit(context(), boundary);
        var context = context();

        adapter.reverse(context, boundary);

        // the reversal moved A from 70 to 100: its pre is 70, derived with the opposite sign
        assertEquals(new BigDecimal("100"), settled(context).after(A).orElseThrow());
        assertEquals(new BigDecimal("70"), settled(context).before(A).orElseThrow());
    }

    @Test
    public void theLedgerServesASettledPositionFromTheReplyWithoutARead() throws Exception {
        var service = funded("ONE_PHASE", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES");
        var adapter = adapter(service);
        var ledger = new QServiceQuantumFactLedger(adapter);
        var context = context();
        adapter.commit(context, boundary(leg("A", "-30"), leg("B", "30")));

        assertEquals(new BigDecimal("70"), ledger.findCurrentValue("Account.balance", "A").orElseThrow());
        assertEquals(new BigDecimal("35"), ledger.findCurrentValue("Account.balance", "B").orElseThrow());
        assertEquals(0, service.reads);
        // an unsettled position still reads
        service.values.put("Account.balance/Z", new BigDecimal("9"));
        assertEquals(new BigDecimal("9"), ledger.findCurrentValue("Account.balance", "Z").orElseThrow());
        assertEquals(1, service.reads);
    }

    @Test
    public void afterTheTransactionTheReplyValueIsNeverServed() throws Exception {
        var service = funded("ONE_PHASE", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES");
        var adapter = adapter(service);
        var ledger = new QServiceQuantumFactLedger(adapter);
        var context = context();
        adapter.commit(context, boundary(leg("A", "-30"), leg("B", "30")));
        settled(context).close();
        service.values.put("Account.balance/A", new BigDecimal("1"));

        assertEquals(new BigDecimal("1"), ledger.findCurrentValue("Account.balance", "A").orElseThrow());
        assertEquals(1, service.reads);
    }

    @Test
    public void withoutTheCapabilityBehaviourIsUnchanged() throws Exception {
        var service = funded("ONE_PHASE", "COMMITTED_READ");
        var adapter = adapter(service);
        var ledger = new QServiceQuantumFactLedger(adapter);
        var context = context();
        adapter.commit(context, boundary(leg("A", "-30"), leg("B", "30")));

        assertNull(settled(context));
        assertFalse(adapter.supportsSettleBalances());
        assertEquals(new BigDecimal("70"), ledger.findCurrentValue("Account.balance", "A").orElseThrow());
        assertEquals(1, service.reads);
    }

    @Test
    public void aServiceThatLeavesBalancesOutFallsBackToTheRead() throws Exception {
        var service = funded("ONE_PHASE", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES");
        service.withheld = true;
        var adapter = adapter(service);
        var ledger = new QServiceQuantumFactLedger(adapter);
        var context = context();
        adapter.commit(context, boundary(leg("A", "-30"), leg("B", "30")));

        assertEquals(new BigDecimal("70"), ledger.findCurrentValue("Account.balance", "A").orElseThrow());
        assertEquals(1, service.reads);
    }

    @Test
    public void aDepositCostsOneRequestToTheServiceInsteadOfTwo() throws Exception {
        for (boolean capable : new boolean[] {false, true}) {
            var service = capable ? funded("ONE_PHASE", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES")
                    : funded("ONE_PHASE", "COMMITTED_READ");
            var adapter = adapter(service);
            var ledger = new QServiceQuantumFactLedger(adapter);
            var context = context();
            // settle, then the read-your-writes of the account for the local record and the response
            adapter.commit(context, boundary(leg("A", "-30"), leg("B", "30")));
            ledger.findCurrentValue("Account.balance", "A");
            ledger.findCurrentValue("Account.balance", "B");
            assertEquals(1, service.commands);
            assertEquals(capable ? 0 : 2, service.reads);
        }
    }

    @Test
    public void theCommandAsksForBalancesOnlyWhenTheServiceAdvertisesThem() throws Exception {
        var plain = funded("ONE_PHASE", "COMMITTED_READ");
        var sent = new ArrayList<LogicalQuantumServiceCommand>();
        var spy = new LogicalQuantumServiceClient() {
            @Override public LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
                sent.add(command);
                return plain.execute(command);
            }
            @Override public LogicalQuantumCapabilities capabilities() { return plain.capabilities(); }
            @Override public LogicalQuantumValueResponse read(LogicalQuantumServiceCommand.LogicalKey key) { return plain.read(key); }
        };
        var spied = adapter0(spy);
        spied.supportsSettleBalances();
        spied.commit(context(), boundary(leg("A", "-30"), leg("B", "30")));
        assertNull(sent.get(0).returnBalances());
        var json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(sent.get(0));
        assertFalse(json, json.contains("returnBalances"));
    }

    private static SettlementQuantumAccessAdapter adapter0(LogicalQuantumServiceClient client) {
        return new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q", client, request -> {
            throw new AssertionError("no provisioning");
        }), "commerce", DEFINITIONS);
    }
}
