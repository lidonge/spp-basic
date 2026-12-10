package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.QuantumJournalStore;
import com.servpp.service.transaction.TransactionContext;

/**
 * The generated runtime re-installs its physical runtime on every call. With a quantum store settled elsewhere
 * (QService, TCC) a concurrent caller must never see the local journal adapter in between: that settles in the
 * local journal instead of the configured store.
 */
public class LocalPhysicalRuntimeInstallRaceTest {
    private QuantumJournalStore savedJournal;
    private QuantumAccessAdapter savedAdapter;

    @Before
    public void save() {
        savedJournal = DefaultTransactionManager.getInstance().getQuantumJournalStore();
        savedAdapter = DefaultTransactionManager.getInstance().getQuantumAccessAdapter();
    }

    @After
    public void restore() {
        DefaultTransactionManager.getInstance().setQuantumStores(savedJournal, savedAdapter);
    }

    private static final class RemoteAdapter implements QuantumAccessAdapter {
        @Override public boolean locksRepositoryRows() { return false; }
        @Override public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }
    }

    @Test
    public void reinstallNeverExposesTheLocalJournalAdapter() throws Exception {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:install_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        LocalPhysicalRuntime runtime = LocalPhysicalRuntime.jdbc(source);
        RemoteAdapter remote = new RemoteAdapter();
        runtime.setQuantumAccessAdapter(remote);
        runtime.install();
        DefaultTransactionManager manager = DefaultTransactionManager.getInstance();
        assertSame(remote, manager.getQuantumAccessAdapter());

        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger wrong = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        Thread[] readers = new Thread[4];
        for (int i = 0; i < readers.length; i++) {
            readers[i] = new Thread(() -> {
                while (!stop.get()) {
                    if (manager.getQuantumAccessAdapter() != remote) wrong.incrementAndGet();
                    reads.incrementAndGet();
                }
            });
            readers[i].start();
        }
        long end = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < end) runtime.install();
        stop.set(true);
        for (Thread reader : readers) reader.join();

        assertEquals("reads of the local journal adapter while re-installing (" + reads.get() + " reads)", 0, wrong.get());
    }
}
