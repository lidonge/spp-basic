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
}
