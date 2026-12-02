package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.amount.AmountException;
import com.servpp.amount.AmountExpr;
import com.servpp.amount.AmountResolver;
import com.servpp.service.AtomicService;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.scenario.IExecutor;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Test;

/**
 * A transfer amount that reads a balance is evaluated by the store that holds the positions, in its locked step, with
 * one evaluator, in every deployment mode. The scenario body below is what the compiler emits for
 * {@code Account.balance -> Bank.balance : <expression over Account.balance>}: it calls
 * {@code QuantumTransferExecution.amount} and moves the provisional amount; the store's evaluation is what is applied.
 */
public class ServerSideAmountTest {
    public static class Account {
        public String id;
        public BigDecimal balance;
        public Account() { }
        Account(String id, String balance) { this.id = id; this.balance = new BigDecimal(balance); }
        public BigDecimal getBalance() { return balance; }
        public void setBalance(BigDecimal value) { balance = value; }
    }

    public static class Bank {
        public String id;
        public BigDecimal balance;
        public Bank() { }
        Bank(String id, String balance) { this.id = id; this.balance = new BigDecimal(balance); }
        public BigDecimal getBalance() { return balance; }
        public void setBalance(BigDecimal value) { balance = value; }
    }

    /** {@code Account.balance -> Bank.balance : expression}, as generated. */
    private static final class Withdraw implements AtomicService, com.servpp.service.runtime.QuantumServiceMetadataProvider {
        private final String expression;
        private final Object[] params;

        Withdraw(String expression, Object... params) {
            this.expression = expression;
            this.params = params;
        }

        @Override public Object execute(Object... arguments) {
            Account account = (Account) arguments[0];
            Bank bank = (Bank) arguments[1];
            BigDecimal amount = QuantumTransferExecution.amount(expression, account, "balance", bank, "balance",
                    new Object[] {"q0", account, "balance"}, params);
            QuantumConstraintProvider.check(amount != null && amount.signum() >= 0, "QUANTUM_TRANSFER_INVALID_AMOUNT");
            QuantumTransferExecution.requireDistinct(account, "balance", bank, "balance");
            account.balance = account.balance.subtract(amount);
            bank.balance = bank.balance.add(amount);
            QuantumTransferExecution.applied();
            return null;
        }

        @Override public List<String> getQuantumAttributeIds() { return List.of("Account.balance", "Bank.balance"); }
        @Override public boolean hasQuantumTransfers() { return true; }
        @Override public String getName() { return "withdraw"; }
        @Override public String getTransactionResourceId() { return "ledger"; }
        @Override public TransactionMode getTransactionMode() { return TransactionMode.QUANTUM; }

        @Override public TransactionParticipant getTransactionParticipant() {
            return new QuantumConservationParticipant("ledger")
                    .conserveArgument(0, "g", "Account.balance", "balance")
                    .conserveArgument(1, "g", "Bank.balance", "balance")
                    .resolveObjectIdentities((type, arguments) -> {
                        for (Object argument : arguments) {
                            if (type.equals("Account") && argument instanceof Account account) return Optional.of(account.id);
                            if (type.equals("Bank") && argument instanceof Bank bank) return Optional.of(bank.id);
                        }
                        return Optional.empty();
                    });
        }
    }

    private static IExecutor executor(Withdraw service, Object... arguments) {
        return new IExecutor() {
            @Override public AtomicService getService() { return service; }
            @Override public Object[] getArguments() { return arguments; }
            @Override public boolean isQuantumUpdate() { return true; }
            @Override public void execute() { service.execute(arguments); }
        };
    }

    // ------------------------------------------------------------------ the two stores

    private static final QuantumDefinition DEFINITION = new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000000", 2);
    private static final Map<String, QuantumDefinition> DEFINITIONS = Map.of("Account.balance", DEFINITION, "Bank.balance", DEFINITION);

    /** A QService double that does what the service does: serialize commands, evaluate the transfers with the shared library. */
    private static class Service implements LogicalQuantumServiceClient {
        final List<String> capabilities;
        final Map<String, BigDecimal> values = new LinkedHashMap<>();
        final AtomicInteger commands = new AtomicInteger();
        final com.servpp.amount.PrefabRegistry prefabs = new com.servpp.amount.PrefabRegistry();

        Service(String... capabilities) { this.capabilities = List.of(capabilities); }

        private static String id(LogicalQuantumServiceCommand.LogicalKey key) { return key.attributeId() + "/" + key.objectId(); }

        @Override public synchronized LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
            commands.incrementAndGet();
            Map<String, BigDecimal> net = new LinkedHashMap<>();
            for (var mutation : command.mutations()) net.put(id(mutation.logicalKey()), new BigDecimal(mutation.delta()));
            if (command.transfers() != null) {
                List<AmountResolver.Transfer> transfers = new ArrayList<>();
                for (var transfer : command.transfers()) {
                    Map<String, String> operands = new LinkedHashMap<>();
                    transfer.operands().forEach((name, key) -> operands.put(name, id(key)));
                    Map<String, BigDecimal> params = new LinkedHashMap<>();
                    transfer.params().forEach((name, value) -> params.put(name, new BigDecimal(value)));
                    transfers.add(new AmountResolver.Transfer(id(transfer.from()), id(transfer.to()),
                            AmountExpr.parse(transfer.expr()), operands, params));
                }
                try {
                    AmountResolver.resolve(transfers, values::get, prefabs, 2).deltas()
                            .forEach((position, delta) -> net.merge(position, delta, BigDecimal::add));
                } catch (AmountException rejected) {
                    return new LogicalQuantumServiceResponse(command.namespace(), command.requestKey(), null,
                            new LogicalQuantumServiceResponse.BoundaryResponse(0, null, command.operation(),
                                    LogicalQuantumServiceResponse.Outcome.BUSINESS_FAILED), null,
                            new LogicalQuantumServiceResponse.FailureReason(
                                    LogicalQuantumServiceResponse.FailureCode.AMOUNT_REJECTED, null, rejected.getMessage()));
                }
            }
            List<LogicalQuantumServiceResponse.Balance> balances = new ArrayList<>();
            List<LogicalQuantumServiceResponse.Balance> deltas = new ArrayList<>();
            for (var mutation : command.mutations()) {
                String id = id(mutation.logicalKey());
                BigDecimal delta = net.get(id);
                BigDecimal after = values.getOrDefault(id, BigDecimal.ZERO).add(delta);
                values.put(id, after);
                balances.add(new LogicalQuantumServiceResponse.Balance(mutation.logicalKey(), after.toPlainString()));
                if (delta.signum() != 0)
                    deltas.add(new LogicalQuantumServiceResponse.Balance(mutation.logicalKey(), delta.toPlainString()));
            }
            return new LogicalQuantumServiceResponse(command.namespace(), command.requestKey(), null,
                    new LogicalQuantumServiceResponse.BoundaryResponse(1, null, command.operation(),
                            LogicalQuantumServiceResponse.Outcome.SUCCESS), null, null, balances,
                    command.transfers() == null ? null : deltas);
        }

        @Override public LogicalQuantumCapabilities capabilities() {
            return new LogicalQuantumCapabilities(capabilities, LogicalQuantumCapabilities.CONTRACT);
        }

        @Override public synchronized LogicalQuantumValueResponse read(LogicalQuantumServiceCommand.LogicalKey key) {
            BigDecimal value = values.get(id(key));
            return value == null ? null : new LogicalQuantumValueResponse(key, value.toPlainString(),
                    value.movePointRight(2).toBigInteger().toString(), List.of("a", "b", "c"), 3);
        }
    }

    private static final List<String> FULL = List.of("ONE_PHASE", "INVOCATION_BOUNDS", "COMMITTED_READ",
            "SETTLE_RETURNS_BALANCES", "SERVER_SIDE_AMOUNT");

    private static Service service(BigDecimal a, BigDecimal b, List<String> capabilities) {
        Service service = new Service(capabilities.toArray(String[]::new));
        service.values.put("Account.balance/A", a);
        service.values.put("Bank.balance/B", b);
        return service;
    }

    private interface Mode {
        /** Runs the scenario once; the participants start from {@code hydratedA}, a possibly stale read. */
        void run(Withdraw scenario, String trace, String hydratedA);
        BigDecimal balanceOfA();
        BigDecimal balanceOfB();
    }

    private static Mode qservice(Service service) {
        return new Mode() {
            @Override public void run(Withdraw scenario, String trace, String hydratedA) {
                DefaultTransactionManager manager = new DefaultTransactionManager();
                var adapter = new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q", service, request -> {
                    throw new AssertionError("no provisioning");
                }), "commerce", DEFINITIONS);
                adapter.supportsSettleBalances();
                manager.setQuantumAccessAdapter(adapter);
                BusinessTraceContext.execute(trace, () -> {
                    manager.execute(List.of(executor(scenario, new Account("A", hydratedA), new Bank("B", "0"))));
                    return null;
                });
            }
            @Override public BigDecimal balanceOfA() { return service.values.get("Account.balance/A"); }
            @Override public BigDecimal balanceOfB() { return service.values.get("Bank.balance/B"); }
        };
    }

    /** The LOCAL journal; counts the evaluations the store performed. */
    private static final class CountingStore extends JdbcQuantumJournalStore {
        final AtomicInteger evaluations = new AtomicInteger();
        CountingStore(JdbcDataSource dataSource) { super(dataSource); }
        @Override public AmountResolver.Resolution evaluateAmounts(TransactionContext context,
                List<AmountResolver.Transfer> transfers, java.util.function.Function<String, BigDecimal> fallback) {
            evaluations.incrementAndGet();
            return super.evaluateAmounts(context, transfers, fallback);
        }
    }

    private static Mode local(CountingStore store) {
        return new Mode() {
            @Override public void run(Withdraw scenario, String trace, String hydratedA) {
                DefaultTransactionManager manager = new DefaultTransactionManager();
                manager.setQuantumJournalStore(store);
                BusinessTraceContext.execute(trace, () -> {
                    manager.execute(List.of(executor(scenario, new Account("A", hydratedA), new Bank("B", "0"))));
                    return null;
                });
            }
            @Override public BigDecimal balanceOfA() { return store.findCurrentValue("Account.balance", "A").orElseThrow(); }
            @Override public BigDecimal balanceOfB() { return store.findCurrentValue("Bank.balance", "B").orElseThrow(); }
        };
    }

    private static CountingStore store(String a, String b) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:amount-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=20000");
        CountingStore store = new CountingStore(dataSource);
        store.seedCurrentValue("g", "Account.balance", "A", new BigDecimal(a));
        store.seedCurrentValue("g", "Bank.balance", "B", new BigDecimal(b));
        return store;
    }

    @After public void clear() { DefaultTransactionManager.clearLastContext(); }

    // ------------------------------------------------------------------ the race, in both modes

    private static void twoConcurrent(Mode mode, String hydratedA) throws Exception {
        CyclicBarrier together = new CyclicBarrier(2);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final String trace = "RACE-" + System.nanoTime() + "-" + i;
            Thread thread = new Thread(() -> {
                try {
                    together.await();
                    mode.run(new Withdraw("($q0 * 0.5)"), trace, hydratedA);
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) thread.join();
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void twoConcurrentHalfBalanceWithdrawalsEndAtAQuarterInQServiceMode() throws Exception {
        for (int round = 0; round < 10; round++) {
            Service service = service(new BigDecimal("100"), BigDecimal.ZERO, FULL);
            Mode mode = qservice(service);
            // both scenarios hydrated 100: the stale read the composed deployment always has
            twoConcurrent(mode, "100");
            assertEquals(0, mode.balanceOfA().compareTo(new BigDecimal("25")));
            assertEquals(0, mode.balanceOfB().compareTo(new BigDecimal("75")));
        }
    }

    @Test public void twoConcurrentHalfBalanceWithdrawalsEndAtAQuarterInLocalMode() throws Exception {
        CountingStore store = store("100", "0");
        Mode mode = local(store);
        twoConcurrent(mode, "100");
        assertEquals(0, mode.balanceOfA().compareTo(new BigDecimal("25")));
        assertEquals(0, mode.balanceOfB().compareTo(new BigDecimal("75")));
        assertEquals("the LOCAL store evaluated both amounts itself", 2, store.evaluations.get());
    }

    // ------------------------------------------------------------------ parity

    private record Outcome(String a, String b, String rejection) { }

    private static Outcome outcome(Mode mode, Withdraw scenario, String trace, String hydratedA) {
        try {
            mode.run(scenario, trace, hydratedA);
            return new Outcome(mode.balanceOfA().stripTrailingZeros().toPlainString(),
                    mode.balanceOfB().stripTrailingZeros().toPlainString(), null);
        } catch (QuantumAmountRejection rejected) {
            return new Outcome(mode.balanceOfA().stripTrailingZeros().toPlainString(),
                    mode.balanceOfB().stripTrailingZeros().toPlainString(), rejected.code());
        }
    }

    @Test public void theSameScenarioGivesTheSameResultsAndRejectionCodesInBothModes() {
        record Case(String expression, Object[] params, String expectedA, String expectedB, String rejection) { }
        List<Case> cases = List.of(
                new Case("($q0 * 0.5)", new Object[0], "50", "50", null),
                new Case("min(($q0 * 0.5), @cap)", new Object[] {"cap", new BigDecimal("30")}, "70", "30", null),
                new Case("roundDown(($q0 / 3), 2)", new Object[0], "66.67", "33.33", null),
                new Case("roundHalfUp((($q0 * 2) / 3), 1)", new Object[0], "33.3", "66.7", null),
                new Case("($q0 >= 100 ? ($q0 - 1) : 0)", new Object[0], "1", "99", null),
                new Case("0", new Object[0], "100", "0", null),
                new Case("($q0 - 150)", new Object[0], "100", "0", "QUANTUM_TRANSFER_INVALID_AMOUNT"),
                new Case("($q0 / @z)", new Object[] {"z", BigDecimal.ZERO}, "100", "0", "QUANTUM_AMOUNT_ARITHMETIC"),
                new Case("($q0 / 3)", new Object[0], "100", "0", "QUANTUM_AMOUNT_SCALE"));
        int n = 0;
        for (Case c : cases) {
            // QService hydrates a stale 100 too; both hold 100 really, so the same scenario must give the same answer
            Outcome viaService = outcome(qservice(service(new BigDecimal("100"), BigDecimal.ZERO, FULL)),
                    new Withdraw(c.expression(), c.params()), "PARITY-S-" + n, "100");
            Outcome viaStore = outcome(local(store("100", "0")), new Withdraw(c.expression(), c.params()), "PARITY-L-" + n, "100");
            n++;
            assertEquals(c.expression(), new Outcome(c.expectedA(), c.expectedB(), c.rejection()), viaService);
            assertEquals(c.expression() + " (LOCAL)", viaService, viaStore);
        }
    }

    @Test public void theStoreResultWinsOverAStaleHydrationInQServiceMode() {
        // the scenario read 40, the service holds 100: half of 100 moves, and the participants end at the settled values
        Service service = service(new BigDecimal("100"), BigDecimal.ZERO, FULL);
        Mode mode = qservice(service);
        mode.run(new Withdraw("($q0 * 0.5)"), "STALE-1", "40");
        assertEquals(0, mode.balanceOfA().compareTo(new BigDecimal("50")));
        assertEquals(0, mode.balanceOfB().compareTo(new BigDecimal("50")));
        var records = QuantumConservationParticipant.getRecords(DefaultTransactionManager.getLastContext());
        QuantumEntanglementBoundary boundary = DefaultTransactionManager.getLastContext().getQuantumEntanglementBoundary();
        assertEquals(0, boundary.getAmountTransfers().size());
        assertEquals(-50, boundary.getRecords().stream().filter(r -> r.getObjectId().equals("A")).findFirst().orElseThrow()
                .getDeltaValue().intValue());
        assertEquals(0, boundary.getRecords().stream().filter(r -> r.getObjectId().equals("A")).findFirst().orElseThrow()
                .getBeforeValue().compareTo(new BigDecimal("100")));
        assertEquals(2, records.size());
    }

    @Test public void aServiceWithoutTheCapabilityRefusesTheScenarioBeforeAnyCommand() {
        Service service = service(new BigDecimal("100"), BigDecimal.ZERO,
                List.of("ONE_PHASE", "INVOCATION_BOUNDS", "COMMITTED_READ", "SETTLE_RETURNS_BALANCES"));
        Mode mode = qservice(service);
        var failure = assertThrows(IllegalStateException.class, () -> mode.run(new Withdraw("($q0 * 0.5)"), "REFUSED-1", "100"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("QUANTUM_SERVER_SIDE_AMOUNT_UNSUPPORTED"));
        assertEquals(0, service.commands.get());
        assertEquals(0, mode.balanceOfA().compareTo(new BigDecimal("100")));
    }

    @Test public void theWireCarriesTheTransfersAndOnlyForAServiceThatAdvertisesThem() throws Exception {
        List<LogicalQuantumServiceCommand> seen = new ArrayList<>();
        Service service = new Service(FULL.toArray(String[]::new)) {
            @Override public synchronized LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
                seen.add(command);
                return super.execute(command);
            }
        };
        service.values.put("Account.balance/A", new BigDecimal("100"));
        service.values.put("Bank.balance/B", BigDecimal.ZERO);
        qservice(service).run(new Withdraw("min(($q0 * 0.5), @cap)", "cap", new BigDecimal("30.50")), "WIRE-1", "100");
        var command = seen.get(0);
        assertEquals(Boolean.TRUE, command.returnBalances());
        assertEquals(1, command.transfers().size());
        var transfer = command.transfers().get(0);
        assertEquals("min(($q0 * 0.5), @cap)", transfer.expr());
        assertEquals("A", transfer.from().objectId());
        assertEquals("B", transfer.to().objectId());
        assertEquals(Map.of("cap", "30.5"), transfer.params());
        assertEquals(Map.of("q0", "A"), Map.of("q0", transfer.operands().get("q0").objectId()));
        // the mutations carry no fixed amount: both positions take part only through the transfer
        assertTrue(command.mutations().stream().allMatch(m -> new BigDecimal(m.delta()).signum() == 0));
        // golden wire text, identical in the QService repository's ServerSideAmountTest
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var golden = new LogicalQuantumServiceCommand(LogicalQuantumServiceCommand.Operation.ENTANGLE, "orders", "withdraw", "wire-2",
                null, LogicalQuantumServiceCommand.AtomicGroupShape.NETTED_GROUP,
                List.of(new LogicalQuantumServiceCommand.Mutation(key("a"), new LogicalQuantumServiceCommand.Definition("INT", "0", "1000", 0), "0"),
                        new LogicalQuantumServiceCommand.Mutation(key("b"), new LogicalQuantumServiceCommand.Definition("INT", "0", "1000", 0), "0")),
                Boolean.TRUE, List.of(new LogicalQuantumServiceCommand.AmountTransfer(key("a"), key("b"), "($balance * 0.5)",
                        Map.of("balance", key("a")), Map.of())));
        assertEquals(GOLDEN_COMMAND, mapper.writeValueAsString(golden));
        var reply = mapper.readValue(GOLDEN_REPLY, LogicalQuantumServiceResponse.class);
        assertEquals("-50", reply.appliedDeltas().get(0).value());
        assertEquals("50", reply.balances().get(0).value());
    }

    private static LogicalQuantumServiceCommand.LogicalKey key(String object) {
        return new LogicalQuantumServiceCommand.LogicalKey("orders", "available", object);
    }

    static final String GOLDEN_COMMAND = "{\"operation\":\"ENTANGLE\",\"namespace\":\"orders\",\"resourceName\":\"withdraw\","
            + "\"requestKey\":\"wire-2\",\"originalRequestKey\":null,\"atomicGroupShape\":\"NETTED_GROUP\",\"mutations\":["
            + "{\"logicalKey\":{\"namespace\":\"orders\",\"attributeId\":\"available\",\"objectId\":\"a\"},\"definition\":{\"numberType\":\"INT\",\"minValue\":\"0\",\"maxValue\":\"1000\",\"scale\":0},\"delta\":\"0\"},"
            + "{\"logicalKey\":{\"namespace\":\"orders\",\"attributeId\":\"available\",\"objectId\":\"b\"},\"definition\":{\"numberType\":\"INT\",\"minValue\":\"0\",\"maxValue\":\"1000\",\"scale\":0},\"delta\":\"0\"}],"
            + "\"returnBalances\":true,\"transfers\":[{\"from\":{\"namespace\":\"orders\",\"attributeId\":\"available\",\"objectId\":\"a\"},"
            + "\"to\":{\"namespace\":\"orders\",\"attributeId\":\"available\",\"objectId\":\"b\"},\"expr\":\"($balance * 0.5)\","
            + "\"operands\":{\"balance\":{\"namespace\":\"orders\",\"attributeId\":\"available\",\"objectId\":\"a\"}},\"params\":{}}]}";

    static final String GOLDEN_REPLY = "{\"namespace\":\"orders\",\"requestKey\":\"wire-2\",\"originalRequestKey\":null,"
            + "\"boundaryResponse\":{\"conservationID\":9000,\"originalConservationID\":null,\"operation\":\"ENTANGLE\",\"status\":\"SUCCESS\"},"
            + "\"receipt\":\"9000\",\"failureReason\":null,"
            + "\"balances\":[{\"logicalKey\":{\"namespace\":\"orders\",\"attributeId\":\"available\",\"objectId\":\"a\"},\"value\":\"50\"}],"
            + "\"appliedDeltas\":[{\"logicalKey\":{\"namespace\":\"orders\",\"attributeId\":\"available\",\"objectId\":\"a\"},\"value\":\"-50\"}]}";

    // ------------------------------------------------------------------ prefab functions

    /** The canonical text the SPP compiler builds from {@code prefab decimal(18,2) feeByTier(decimal amount, decimal rate,
     *  decimal minimum) { return max(roundHalfUp(amount * rate, 2), minimum); }} (asserted in the lang module). */
    private static final String FEE_TEXT = "spp-prefab/1\nfeeByTier\n1\namount,rate,minimum\n"
            + "max(roundHalfUp((@amount * @rate), 2), @minimum)";

    private static com.servpp.amount.PrefabArtifact fee() {
        var artifact = com.servpp.amount.PrefabArtifact.parse(FEE_TEXT);
        QuantumPrefabs.register(FEE_TEXT, artifact.hash());
        return artifact;
    }

    @Test public void aFeeTierPrefabWithAMinimumGivesTheSameResultInBothModes() {
        var fee = fee();
        record Case(String rate, String minimum, String expectedA, String expectedB) { }
        for (Case c : List.of(new Case("0.0175", "1", "98.25", "1.75"), new Case("0.0175", "5", "95", "5"),
                new Case("0.5", "1", "50", "50"))) {
            String expression = fee.reference() + "($q0, @rate, @minimum)";
            Object[] params = {"rate", new BigDecimal(c.rate()), "minimum", new BigDecimal(c.minimum())};
            Service service = service(new BigDecimal("100"), BigDecimal.ZERO, FULL);
            service.prefabs.register(fee);
            Outcome viaService = outcome(qservice(service), new Withdraw(expression, params), "FEE-S-" + c.rate() + c.minimum(), "100");
            Outcome viaStore = outcome(local(store("100", "0")), new Withdraw(expression, params), "FEE-L-" + c.rate() + c.minimum(), "100");
            assertEquals(new Outcome(c.expectedA(), c.expectedB(), null), viaService);
            assertEquals(viaService, viaStore);
        }
    }

    @Test public void anUnknownOrMismatchedPrefabHashIsRefusedInBothModes() {
        var fee = fee();
        String other = "0".repeat(64);
        String unknown = "nosuch#" + fee.hash() + "($q0, @rate, @minimum)";
        String mismatched = "feeByTier#" + other + "($q0, @rate, @minimum)";
        Object[] params = {"rate", new BigDecimal("0.5"), "minimum", BigDecimal.ONE};
        for (String[] c : new String[][] {{unknown, "QUANTUM_FUNCTION_UNKNOWN"}, {mismatched, "QUANTUM_FUNCTION_HASH_MISMATCH"}}) {
            Service service = service(new BigDecimal("100"), BigDecimal.ZERO, FULL);
            service.prefabs.register(fee);
            Outcome viaService = outcome(qservice(service), new Withdraw(c[0], params), "BAD-S-" + c[1], "100");
            Outcome viaStore = outcome(local(store("100", "0")), new Withdraw(c[0], params), "BAD-L-" + c[1], "100");
            assertEquals(new Outcome("100", "0", c[1]), viaService);
            assertEquals(viaService, viaStore);
        }
    }

    @Test public void theGeneratedApplicationRegistersItsPrefabsAtStartupAndRefusesAForgedHash() {
        var fee = com.servpp.amount.PrefabArtifact.parse(FEE_TEXT);
        var index = new java.util.Properties();
        index.setProperty("prefab.count", "1");
        index.setProperty("prefab.0.name", "feeByTier");
        index.setProperty("prefab.0.hash", fee.hash());
        index.setProperty("prefab.0.text", FEE_TEXT);
        com.servpp.service.runtime.GeneratedApplicationDeployment.registerPrefabs(index);
        assertEquals(fee.hash(), QuantumPrefabs.local().find("feeByTier", fee.hash()).hash());
        index.setProperty("prefab.0.hash", "0".repeat(64));
        assertThrows(IllegalStateException.class, () -> com.servpp.service.runtime.GeneratedApplicationDeployment.registerPrefabs(index));
    }
}
