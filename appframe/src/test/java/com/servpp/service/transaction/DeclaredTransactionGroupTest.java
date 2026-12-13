package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.scenario.IExecutor;
import com.servpp.service.scenario.ITransactionGroup;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeclaredTransactionGroupTest {

    @Test public void sagaDoesNotWrapLocalNodesInOneQuantumAccessScope() {
        DefaultTransactionManager manager = DefaultTransactionManager.getInstance();
        QuantumAccessAdapter previous = manager.getQuantumAccessAdapter();
        List<TransactionMode> scopes = new ArrayList<>();
        manager.setQuantumAccessAdapter(new QuantumAccessAdapter() {
            public void executeInAccessScope(Runnable action) {
                scopes.add(DeclaredTransactionContext.currentMode()); action.run();
            }
            public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }
        });
        try {
            DeclaredTransactionContext.execute(TransactionMode.SAGA, () -> manager.execute(List.of(new IExecutor() {
                public Service getService() { return null; }
                public void execute() {
                    assertEquals(TransactionMode.SAGA, DeclaredTransactionContext.currentMode());
                    DeclaredTransactionContext.execute(TransactionMode.AT, () -> manager.execute(List.of()));
                    assertEquals(TransactionMode.SAGA, DeclaredTransactionContext.currentMode());
                }
            })));
            assertEquals(List.of(TransactionMode.AT), scopes);
            assertNull(DeclaredTransactionContext.currentMode());
        } finally { manager.setQuantumAccessAdapter(previous); DefaultTransactionManager.clearLastContext(); }
    }

    @Test public void sagaLocalCommitIsNotTechnicallyRolledBackByAnOuterFailure() {
        List<String> events = new ArrayList<>();
        DefaultTransactionManager manager = DefaultTransactionManager.getInstance();
        IExecutor parent = new IExecutor() {
            public Service getService() { return null; }
            public void execute() {
                DeclaredTransactionContext.execute(TransactionMode.AT,
                        () -> SourceTransactionUpdates.execute(executor(new Action("local", TransactionMode.AT, events), false)));
                throw new IllegalStateException("later Saga node");
            }
        };
        assertThrows(IllegalStateException.class, () -> DeclaredTransactionContext.execute(TransactionMode.SAGA,
                () -> manager.execute(List.of(parent))));
        assertEquals(List.of("begin:local", "execute:local", "commit:local"), events);
    }

    private IExecutor executor(Action service, boolean fail) {
        return new IExecutor() {
            public Service getService() { return service; }
            public void execute() {
                service.events.add("execute:" + service.name);
                if (fail) throw new IllegalStateException("injected");
            }
        };
    }
    private record Action(String name, TransactionMode mode, List<String> events) implements Service, TransactionalService {
        public String getName() { return name; }
        public Object execute(Object... roles) { return null; }
        public String getTransactionResourceId() { return name; }
        public TransactionMode getTransactionMode() { return mode; }
        public TransactionParticipant getTransactionParticipant() {
            return new TransactionParticipant() {
                public String getResourceId() { return name; }
                public void begin(TransactionContext c) { events.add("begin:" + name); }
                public void commit(TransactionContext c) { events.add("commit:" + name); }
                public void rollback(TransactionContext c, Throwable cause) { events.add("rollback:" + name); }
            };
        }
    }
}
