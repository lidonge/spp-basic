package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.runtime.*;
import com.servpp.service.scenario.*;
import com.servpp.service.jdbc.JdbcTransactionScope;
import java.util.*;
import java.util.concurrent.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;
import static org.junit.Assert.*;

public class AutomaticTransactionUpdatesTest {
    private QuantumAccessAdapter previousAdapter;
    private QuantumJournalStore previousStore;
    @Before public void isolateCoordinator() {
        var manager=DefaultTransactionManager.getInstance();
        previousAdapter=manager.getQuantumAccessAdapter(); previousStore=manager.getQuantumJournalStore();
        manager.setQuantumJournalStore(new InMemoryQuantumJournalStore());
    }
    @After public void restoreCoordinator() {
        var manager=DefaultTransactionManager.getInstance();
        manager.setQuantumJournalStore(previousStore); manager.setQuantumAccessAdapter(previousAdapter);
        DefaultTransactionManager.clearLastContext();
    }
    private static void await(CountDownLatch latch) {
        try { assertTrue("Writes did not overlap", latch.await(5,TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
    }
    private record Write(String name, List<String> events, TransactionMode mode) implements Service, TransactionalService, GeneratedServiceKindProvider {
        Write(String name, List<String> events) { this(name, events, TransactionMode.LOCAL); }
        public String getName() { return name; }
        public Object execute(Object... arguments) { return null; }
        public TransactionMode getTransactionMode() { return mode; }
        public String getTransactionResourceId() { return "records"; }
        public GeneratedServiceKind getGeneratedServiceKind() { return GeneratedServiceKind.ATOMIC_UPDATE; }
        public TransactionParticipant getTransactionParticipant() {
            return new TransactionParticipant() {
                public String getResourceId() { return "records"; }
                public void commit(TransactionContext context) { events.add("commit:"+name); }
                public void rollback(TransactionContext context, Throwable failure) { events.add("rollback:"+name); }
            };
        }
    }
    private IExecutor update(String name, List<String> events, Object target, Runnable action) {
        return update(name, events, target, action, TransactionMode.LOCAL);
    }
    private IExecutor update(String name, List<String> events, Object target, Runnable action, TransactionMode mode) {
        return new IExecutor() {
            private final Write service = new Write(name, events, mode);
            public Service getService() { return service; }
            public Object[] getArguments() { return new Object[]{target}; }
            public boolean isPreparedOrdinaryUpdate() { return true; }
            public void prepareForParallelExecution() { events.add("prepare:"+name); }
            public void execute() { action.run(); events.add("end:"+name); }
        };
    }
    private ITransactionGroup group(boolean parallel, IExecutor... calls) {
        return new ITransactionGroup() {
            public boolean usesSourceTransactionPlan() { return true; }
            public boolean parallelOrdinaryUpdates() { return parallel; }
            public IExecutor[] getServices() { return calls; }
        };
    }
    @Test public void ordinaryWritesOverlapAndInheritTheOriginalTransaction() {
        var events = Collections.synchronizedList(new ArrayList<String>());
        var entered = new CountDownLatch(2);
        var contexts = Collections.synchronizedSet(new HashSet<String>());
        Runnable action = () -> {
            assertEquals(TransactionMode.LOCAL,DeclaredTransactionContext.currentMode());
            assertTrue(DefaultTransactionManager.getInstance().isExecutingTransaction());
            assertTrue(SourceTransactionPlan.isActive());
            contexts.add(DefaultTransactionManager.getLastContext().getId());
            assertTrue(events.containsAll(List.of("prepare:a","prepare:b")));
            entered.countDown(); await(entered);
        };
        group(true,update("a",events,new Object(),action),update("b",events,new Object(),action)).execute();
        assertEquals(1,contexts.size());
        assertTrue(events.indexOf("commit:a") > events.indexOf("end:b"));
        assertTrue(events.indexOf("commit:b") > events.indexOf("end:a"));
    }
    @Test public void failureWaitsForStartedSiblingBeforeRollback() {
        var events = Collections.synchronizedList(new ArrayList<String>());
        var entered = new CountDownLatch(2);
        var failure = assertThrows(IllegalStateException.class, () -> group(true,
                update("a",events,new Object(),() -> { entered.countDown(); await(entered); throw new IllegalStateException("WRITE_FAILED"); }),
                update("b",events,new Object(),() -> { entered.countDown(); await(entered); events.add("sibling-finished"); })).execute());
        assertEquals("WRITE_FAILED",failure.getMessage());
        assertTrue(events.indexOf("rollback:a") > events.indexOf("sibling-finished"));
        assertTrue(events.indexOf("rollback:b") > events.indexOf("sibling-finished"));
        assertFalse(events.stream().anyMatch(e -> e.startsWith("commit:")));
    }
    @Test public void sameParticipantAndDefaultPolicyKeepOrder() {
        var events = Collections.synchronizedList(new ArrayList<String>()); Object shared = new Object();
        group(true,update("a",events,shared,() -> {}),update("b",events,shared,() -> assertTrue(events.contains("end:a")))).execute();
        events.clear();
        group(false,update("a",events,new Object(),() -> {}),update("b",events,new Object(),() -> assertTrue(events.contains("end:a")))).execute();
    }
    /** LOCAL boundaries keep source order at runtime (the generator places ready quantum first); other modes reorder here. */
    @Test public void quantumCompletesBeforeReadyOrdinaryUpdates() {
        var events = Collections.synchronizedList(new ArrayList<String>());
        var quantum = new IExecutor() {
            public Service getService() { return new Write("quantum",events,TransactionMode.AT); }
            public boolean isQuantumUpdate() { return true; }
            public void execute() { events.add("quantum"); }
        };
        group(true,update("a",events,new Object(),() -> assertTrue(events.contains("quantum")),TransactionMode.AT),quantum,
                update("b",events,new Object(),() -> assertTrue(events.contains("quantum")),TransactionMode.AT)).execute();
    }
    @Test public void delegatedQuantumKeepsItsProviderModeAndPriority() {
        var events=Collections.synchronizedList(new ArrayList<String>());
        var delegated=new IExecutor() {
            public Service getService() { return new Service() {
                public String getName() { return "quantumFacade"; }
                public Object execute(Object... arguments) { return null; }
            }; }
            public TransactionMode getTransactionModeHint() { return TransactionMode.LOCAL; }
            public boolean isQuantumUpdate() { return true; }
            public void execute() { events.add("quantum-finished"); }
        };
        group(true,update("a",events,new Object(),() -> assertTrue(events.contains("quantum-finished")),TransactionMode.AT),
                delegated,update("b",events,new Object(),() -> assertTrue(events.contains("quantum-finished")),TransactionMode.AT)).execute();
    }
    @Test public void borrowedJdbcWorkersRollBackTogetherAndNeverAutocommit() throws Exception {
        var source = new JdbcDataSource(); source.setURL("jdbc:h2:mem:auto_"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        try (var connection=source.getConnection(); var statement=connection.createStatement()) { statement.execute("create table facts(fact_value integer)"); }
        var events = Collections.synchronizedList(new ArrayList<String>());
        assertThrows(IllegalStateException.class, () -> JdbcTransactionScope.execute(source,connection -> {
            group(true,update("a",events,new Object(),() -> insert(source,connection,1)),
                    update("b",events,new Object(),() -> { insert(source,connection,2); throw new IllegalStateException("WRITE_FAILED"); })).execute();
            return null;
        }));
        assertTrue(JdbcTransactionScope.currentConnections().isEmpty());
        try (var connection=source.getConnection(); var statement=connection.createStatement(); var result=statement.executeQuery("select count(*) from facts")) {
            assertTrue(result.next()); assertEquals(0,result.getInt(1));
            statement.execute("SHUTDOWN");
        }
    }
    @Test public void conditionalBodyEnlistsConcurrentWritesInItsLocalBoundary() {
        var events=Collections.synchronizedList(new ArrayList<String>()); var entered=new CountDownLatch(2);
        var wrapper=new IExecutor() {
            public Service getService() { return null; }
            public void execute() { SourceTransactionUpdates.executeParallel(List.of(
                update("a",events,new Object(),() -> { entered.countDown(); await(entered); }),
                update("b",events,new Object(),() -> { entered.countDown(); await(entered); }))); }
        };
        new ITransactionGroup() {
            public boolean usesSourceTransactionPlan() { return true; }
            public boolean parallelOrdinaryUpdates() { return true; }
            public TransactionMode getDeclaredTransactionMode() { return TransactionMode.LOCAL; }
            public IExecutor[] getServices() { return new IExecutor[]{wrapper}; }
        }.execute();
        assertTrue(events.containsAll(List.of("commit:a","commit:b")));
    }
    private record Calculation() implements Service, GeneratedServiceKindProvider {
        public String getName() { return "calculate"; }
        public Object execute(Object... values) { return null; }
        public GeneratedServiceKind getGeneratedServiceKind() { return GeneratedServiceKind.ATOMIC_CALCULATE; }
    }
    @Test public void calculationRemainsAnExecutionBarrier() {
        var events=Collections.synchronizedList(new ArrayList<String>());
        var calculation=new IExecutor() {
            public Service getService() { return new Calculation(); }
            public void execute() { assertTrue(events.contains("end:a")); events.add("calculated"); }
        };
        group(true,update("a",events,new Object(),() -> {}),calculation,
                update("b",events,new Object(),() -> assertTrue(events.contains("calculated")))).execute();
    }
    private ITransactionGroup localGroup(IExecutor... calls) {
        return new ITransactionGroup() {
            public boolean usesSourceTransactionPlan() { return true; }
            public boolean parallelOrdinaryUpdates() { return true; }
            public TransactionMode getDeclaredTransactionMode() { return TransactionMode.LOCAL; }
            public IExecutor[] getServices() { return calls; }
        };
    }
    private static IExecutor barrier(String name, List<String> events, String... completed) {
        return new IExecutor() {
            public Service getService() { return null; }
            public void execute() { assertTrue(events.toString(), events.containsAll(List.of(completed))); events.add(name); }
        };
    }
    /** Generated form of an explicit serial group inside a transaction: one executor running its updates in order. */
    private IExecutor serialGroup(List<String> events, Thread owner, IExecutor... updates) {
        return new IExecutor() {
            public Service getService() { return null; }
            public void execute() {
                for (var update : updates) { assertSame(owner, Thread.currentThread()); SourceTransactionUpdates.execute(update); }
            }
        };
    }
    private IExecutor overlapping(String name, List<String> events, CountDownLatch entered, String... completed) {
        return update(name, events, new Object(), () -> {
            assertTrue(events.toString(), events.containsAll(List.of(completed)));
            entered.countDown(); await(entered);
        });
    }
    @Test public void checkBetweenUpdatesSplitsThemIntoSeparateSerialPhases() {
        var events = Collections.synchronizedList(new ArrayList<String>());
        var first = new CountDownLatch(2); var second = new CountDownLatch(2);
        localGroup(overlapping("a",events,first), overlapping("b",events,first),
                barrier("checked",events,"end:a","end:b"),
                overlapping("c",events,second,"checked"), overlapping("d",events,second,"checked")).execute();
        assertTrue(events.indexOf("prepare:c") > events.indexOf("checked"));
        assertTrue(events.containsAll(List.of("commit:a","commit:b","commit:c","commit:d")));
    }
    @Test public void explicitSerialGroupIsNeverParallelisedAndBoundsAutomaticRuns() {
        var events = Collections.synchronizedList(new ArrayList<String>()); Thread owner = Thread.currentThread();
        var after = new CountDownLatch(2);
        localGroup(update("a",events,new Object(),() -> {}),
                serialGroup(events,owner,
                        update("c",events,new Object(),() -> { assertSame(owner,Thread.currentThread()); assertTrue(events.contains("end:a")); }),
                        update("d",events,new Object(),() -> { assertSame(owner,Thread.currentThread()); assertTrue(events.contains("end:c")); })),
                overlapping("e",events,after,"end:d"), overlapping("f",events,after,"end:d")).execute();
        assertFalse(events.contains("prepare:c")); assertFalse(events.contains("prepare:d"));
    }
    @Test public void mixedExplicitGroupAutomaticRunAndCheckBarrier() {
        var events = Collections.synchronizedList(new ArrayList<String>()); Thread owner = Thread.currentThread();
        var head = new CountDownLatch(2); var tail = new CountDownLatch(2);
        localGroup(overlapping("a",events,head), overlapping("b",events,head),
                serialGroup(events,owner,
                        update("c",events,new Object(),() -> assertTrue(events.containsAll(List.of("end:a","end:b")))),
                        update("d",events,new Object(),() -> assertTrue(events.contains("end:c")))),
                update("e",events,new Object(),() -> assertTrue(events.contains("end:d"))),
                barrier("checked",events,"end:e"),
                overlapping("f",events,tail,"checked"), overlapping("g",events,tail,"checked")).execute();
        assertFalse(events.contains("prepare:c")); assertFalse(events.contains("prepare:d"));
        for (String name : List.of("a","b","c","d","e","f","g")) assertTrue(events.contains("commit:" + name));
    }
    private record SagaWrite(String name, List<String> events) implements Service, TransactionalService, CompensationRuleProvider, GeneratedServiceKindProvider {
        public String getName() { return name; }
        public Object execute(Object... arguments) { return null; }
        public TransactionMode getTransactionMode() { return TransactionMode.SAGA; }
        public String getTransactionResourceId() { return name; }
        public GeneratedServiceKind getGeneratedServiceKind() { return GeneratedServiceKind.ATOMIC_UPDATE; }
        public List<String> getCompensationServiceNames() { return List.of("undo"+name); }
    }
    @Test public void concurrentSagaWaitsForCommittedSiblingThenCompensatesIt() {
        var events=Collections.synchronizedList(new ArrayList<String>()); var entered=new CountDownLatch(2);
        var contexts=Collections.synchronizedSet(new HashSet<String>());
        var container=com.servpp.service.server.DefaultServiceContainer.getInstance();
        String undo="undoconcurrentSibling";
        container.registerService(undo,new Service() {
            public String getName() { return undo; }
            public Object execute(Object... values) { events.add("compensated"); return null; }
        });
        try {
            var sibling=new IExecutor() {
                public Service getService() { return new SagaWrite("concurrentSibling",events); }
                public Object[] getArguments() { return new Object[]{new Object()}; }
                public boolean isPreparedOrdinaryUpdate() { return true; }
                public void execute() {
                    contexts.add(DefaultTransactionManager.getLastContext().getId()); entered.countDown(); await(entered);
                    events.add("sibling-finished");
                }
            };
            var failed=new IExecutor() {
                public Service getService() { return new SagaWrite("concurrentFailure",events); }
                public Object[] getArguments() { return new Object[]{new Object()}; }
                public boolean isPreparedOrdinaryUpdate() { return true; }
                public void execute() {
                    contexts.add(DefaultTransactionManager.getLastContext().getId()); entered.countDown(); await(entered);
                    throw new IllegalStateException("SAGA_WRITE_FAILED");
                }
            };
            var failure=assertThrows(IllegalStateException.class,() -> group(true,sibling,failed).execute());
            assertEquals("SAGA_WRITE_FAILED",failure.getMessage());
            assertEquals(2,contexts.size()); assertEquals(0,failure.getSuppressed().length);
            assertTrue(events.indexOf("compensated") > events.indexOf("sibling-finished"));
        } finally { container.clear(); }
    }
    private static void insert(JdbcDataSource source,java.sql.Connection owner,int value) {
        var connection=JdbcTransactionScope.currentConnection(source).orElseThrow(); assertSame(owner,connection);
        try (var statement=connection.prepareStatement("insert into facts values(?)")) {
            assertFalse(connection.getAutoCommit()); statement.setInt(1,value); statement.executeUpdate();
        } catch(java.sql.SQLException failure) { throw new IllegalStateException(failure); }
    }
}
