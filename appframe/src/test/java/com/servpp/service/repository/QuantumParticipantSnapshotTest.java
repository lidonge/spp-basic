package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import org.junit.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.Assert.*;

public class QuantumParticipantSnapshotTest {
    public static class Account extends com.servpp.service.ngr.TestModel {
        public String code;
        public BigDecimal balance;
        public String getCode() { return code; }
        public void setCode(String v) { code=v; }
        public BigDecimal getBalance() { return balance; }
        public void setBalance(BigDecimal v) { balance=v; }
    }
    public static class History extends com.servpp.service.ngr.TestModel {
        public Account original;
        public List<Account> attempts;
        public Account current;
        public Account getOriginal() { return original; }
        public void setOriginal(Account v) { original=v; }
        public List<Account> getAttempts() { return attempts; }
        public void setAttempts(List<Account> v) { attempts=v; }
        public Account getCurrent() { return current; }
        public void setCurrent(Account v) { current=v; }
    }
    @Test public void laterNativeGivenReplacesQuantumValueForSameKey() throws Exception {
        var p = new Properties();
        p.setProperty("tables", "ACCOUNTS");
        p.setProperty("table.ACCOUNTS.businessType", "Account");
        p.setProperty("table.ACCOUNTS.primaryKeys", "code");
        p.setProperty("table.ACCOUNTS.columns", "code");
        p.setProperty("table.ACCOUNTS.column.code.type", "VARCHAR");
        var ds = new DriverManagerJdbcDataSource("org.h2.Driver",
                "jdbc:h2:mem:given_replace_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", null, null);
        var ledger = new JdbcQuantumJournalStore(ds);
        var store = new JdbcObjectSnapshotStore(ds, ParticipantSnapshotJson::encode);
        var facts = new QuantumRepositoryFacts(new ObjectMapper(), ledger,
                TestRepository.tables(AppDdlCatalog.fromProperties(p))::get, List.of("Account.balance"), store);
        var account = new Account(); account.code = "A"; account.balance = BigDecimal.TEN;
        com.servpp.service.jdbc.JdbcTransactionScope.execute(ds, connection -> {
            com.servpp.service.runtime.TestFixtureContext.execute(() -> facts.initialize("Account", "A", account));
            return null;
        });
        account.balance = BigDecimal.ZERO;
        com.servpp.service.jdbc.JdbcTransactionScope.execute(ds, connection -> {
            com.servpp.service.runtime.TestFixtureContext.execute(() -> facts.initialize("Account", "A", account));
            return null;
        });
        assertEquals(0, BigDecimal.ZERO.compareTo(ledger.findCurrentValue("Account.balance", "A").orElseThrow()));
    }

    @Test public void externalAccountReadDoesNotRequireOrCreateALedgerPosition() throws Exception {
        var mapping = new Properties();
        mapping.setProperty("tables", "ACCOUNTS");
        mapping.setProperty("table.ACCOUNTS.businessType", "Account");
        mapping.setProperty("table.ACCOUNTS.primaryKeys", "code");
        mapping.setProperty("table.ACCOUNTS.columns", "code");
        mapping.setProperty("table.ACCOUNTS.concurrency", "snapshot");
        mapping.setProperty("table.ACCOUNTS.column.code.type", "VARCHAR");
        var source = new DriverManagerJdbcDataSource("org.h2.Driver",
                "jdbc:h2:mem:external_quantum_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", null, null);
        var ledger = new JdbcQuantumJournalStore(source);
        var store = new JdbcObjectSnapshotStore(source, ParticipantSnapshotJson::encode);
        var repository = new TestRepository(store, new ObjectMapper())
                .useAppDdlCatalog(AppDdlCatalog.fromProperties(mapping));
        repository.useQuantumFacts(ledger, List.of("Account.balance"));
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("create table ACCOUNTS(code varchar primary key)");
            statement.executeUpdate("insert into ACCOUNTS values ('A')");
        }
        var account = repository.require("Account", "A", Account.class);
        assertEquals("A", account.getCode());
        assertNull(account.getBalance());
        assertFalse(ledger.findCurrentValue("Account.balance", "A").isPresent());
        assertFalse(store.find("Account", "A").isPresent());
        ledger.seedCurrentValue("funds", "Account.balance", "A", BigDecimal.TEN);
        assertEquals(0, BigDecimal.TEN.compareTo(repository.require("Account", "A", Account.class).getBalance()));
    }

    @Test public void quantumHydrationPreservesHistoricalSnapshotSubtrees() throws Exception {
        var p = new Properties(); p.setProperty("tables","HISTORY,ACCOUNTS");
        p.setProperty("table.HISTORY.businessType","History");p.setProperty("table.HISTORY.snapshotFacts","original,attempts");
        p.setProperty("table.ACCOUNTS.businessType","Account");p.setProperty("table.ACCOUNTS.primaryKeys","code");
        p.setProperty("table.ACCOUNTS.columns","code");p.setProperty("table.ACCOUNTS.column.code.type","VARCHAR");
        var mapper = new ObjectMapper();
        var ds = new DriverManagerJdbcDataSource("org.h2.Driver","jdbc:h2:mem:history_"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1",null,null);
        var ledger = new JdbcQuantumJournalStore(ds);
        var store = new JdbcObjectSnapshotStore(ds,ParticipantSnapshotJson::encode);
        var catalog = AppDdlCatalog.fromProperties(p);
        var facts = new QuantumRepositoryFacts(mapper,ledger,TestRepository.tables(catalog)::get,List.of("Account.balance"),store);
        var images = new StoredFacts(TestRepository.tables(catalog)::get, f -> mapper.convertValue(f, Object.class), () -> TestRepository.referencing(catalog));
        images.useQuantum(facts.attributes());
        var account = new Account();account.code="A";account.balance=new BigDecimal("10");
        var history = new History();history.original=account;history.attempts=List.of(account);history.current=account;
        var stored = mapper.valueToTree(images.of(history));
        assertEquals(0,new BigDecimal(stored.path("original").path("balance").asText()).compareTo(BigDecimal.TEN));
        assertEquals(0,new BigDecimal(stored.path("attempts").get(0).path("balance").asText()).compareTo(BigDecimal.TEN));
        assertFalse(stored.path("current").has("balance"));
        ledger.seedCurrentValue("funds","Account.balance","A",new BigDecimal("99"));
        var loaded = mapper.treeToValue(stored,History.class);
        facts.hydrate("History","H",loaded);
        assertEquals(0,BigDecimal.TEN.compareTo(loaded.original.balance));
        assertEquals(0,BigDecimal.TEN.compareTo(loaded.attempts.get(0).balance));
        assertEquals(0,new BigDecimal("99").compareTo(loaded.current.balance));
    }

    /** A test expectation reads a quantum fact from the ledger the repository reads from, not from the local journal. */
    @Test public void currentQuantumFactComesFromTheRepositoryLedger() throws Exception {
        var mapping = new Properties();
        mapping.setProperty("tables", "ACCOUNTS");
        mapping.setProperty("table.ACCOUNTS.businessType", "Account");
        mapping.setProperty("table.ACCOUNTS.primaryKeys", "code");
        mapping.setProperty("table.ACCOUNTS.columns", "code");
        mapping.setProperty("table.ACCOUNTS.column.code.type", "VARCHAR");
        var source = new DriverManagerJdbcDataSource("org.h2.Driver",
                "jdbc:h2:mem:remote_ledger_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", null, null);
        var remote = new Remote(source);
        var store = new JdbcObjectSnapshotStore(source, ParticipantSnapshotJson::encode);
        var repository = new TestRepository(store, new ObjectMapper())
                .useAppDdlCatalog(AppDdlCatalog.fromProperties(mapping));
        repository.useQuantumFacts(remote, List.of("Account.balance"));
        assertEquals(0, BigDecimal.TEN.compareTo(repository.currentQuantumFact("Account", "A", "balance").orElseThrow()));
        assertTrue(repository.currentQuantumFact("Account", "Z", "balance").isEmpty());
        assertTrue(repository.currentQuantumFact("Account", "A", "code").isEmpty());
        assertTrue(repository.currentQuantumFact("Other", "A", "balance").isEmpty());
    }

    /** A ledger that is not this process journal: only the point read exists, as on a quantum service. */
    private static final class Remote implements com.servpp.service.transaction.QuantumFactLedger {
        private final javax.sql.DataSource source;
        Remote(javax.sql.DataSource source) { this.source = source; }
        @Override public Optional<BigDecimal> findCurrentValue(String attributeId, String objectId) {
            return attributeId.equals("Account.balance") && objectId.equals("A") ? Optional.of(BigDecimal.TEN) : Optional.empty();
        }
        @Override public void initializeZeroValueIfAbsent(String attributeId, String objectId) { throw new UnsupportedOperationException(); }
        @Override public void initializeValueIfAbsent(String attributeId, String objectId, BigDecimal v) { throw new UnsupportedOperationException(); }
        @Override public void insertInitialValue(String attributeId, String objectId, BigDecimal v) { throw new UnsupportedOperationException(); }
        @Override public javax.sql.DataSource getDataSource() { return null; }
    }
}
