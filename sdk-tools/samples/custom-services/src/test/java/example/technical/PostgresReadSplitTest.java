package example.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.query.BoundQuery;
import com.servpp.service.query.QueryBinding;
import com.servpp.service.repository.*;
import com.servpp.service.runtime.*;
import com.servpp.service.technical.*;
import com.servpp.service.technical.postgres.ReplicaRead;
import example.generated.ledger.model.*;
import example.generated.ledger.repo.EntryTable;
import example.generated.ledger.repo.FeeTable;
import example.generated.ledger.service.SimpleFindEntry;
import example.generated.ledger.service.SimpleFindFee;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import static org.junit.Assert.*;

/**
 * Dedicated PostgreSQL fixture. Both tables have key A, amount 1 on two paused standbys and 2 on the primary.
 * Set spp.test.split.primary to the JDBC URL and pgreplica.hikariConfig to the multi-host standby pool file.
 */
public class PostgresReadSplitTest {
    private final SimpleFindEntry strong = new SimpleFindEntry();
    private final SimpleFindFee weak = new SimpleFindFee();
    private JdbcObjectRepository repository;
    private DriverManagerJdbcDataSource primary;

    @Before public void wire() {
        String url = System.getProperty("spp.test.split.primary");
        Assume.assumeNotNull(url, System.getProperty("pgreplica.hikariConfig"));
        primary = new DriverManagerJdbcDataSource("org.postgresql.Driver", url, "postgres", null);
        repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(primary, Object::toString), new ObjectMapper())
                .useAppDdlCatalog(AppDdlCatalog.empty())
                .useTables(List.of(new EntryTable(), new FeeTable()));
        var reads = new RepositoryReads(() -> repository, null);
        strong.configureRepositoryReads(reads);
        weak.configureRepositoryReads(reads);
    }

    private void checkReads(int entryAmount, int feeAmount) {
        GeneratedServiceEntry.inTestScenario(() -> {
            ParticipantIdentity.execute(() -> {
                var fee = new Fee().tier("A");
                weak.execute(new FindFeeRequest().fee(fee));
                assertEquals(feeAmount, fee.getAmount().intValueExact());
                assertEquals(0, ReadIdentityCache.rows());
                assertEquals(2, repository.find("Fee", "A", Fee.class).orElseThrow().getAmount().intValueExact());
                assertEquals(1, ReadIdentityCache.rows());
                weak.findFee(fee);
                assertEquals(feeAmount, fee.getAmount().intValueExact());
                var entry = new Entry().code("A");
                strong.findEntry(entry);
                assertEquals(entryAmount, entry.getAmount().intValue());
                strong.execute(new FindEntryRequest().entry(entry));
                assertEquals(entryAmount, entry.getAmount().intValue());
            });
            return null;
        });
    }

    @Test public void generatedQueriesBypassCacheAndReadOwnUncommittedWrite() throws Exception {
        checkReads(2, 1);
        JdbcTransactionScope.execute(primary, connection -> {
            try (var statement = connection.createStatement()) {
                assertEquals(1, statement.executeUpdate("update ledger_entries set amount=3 where code='A'"));
                checkReads(3, 2);
                try (var view = ReadSource.open(ReadSource.primary(), () -> repository)) {
                    assertSame(connection, view.repository().get().withQueryConnection(c -> c));
                }
                assertFalse(connection.isClosed());
                statement.executeUpdate("update ledger_entries set amount=2 where code='A'");
            }
            return null;
        });
        checkReads(2, 1);
    }

    @Test public void concurrentMybatisCallsReachBothStandbysAndKeepPrimarySeparate() throws Exception {
        var query = new BoundQuery(new QueryBinding("entries", "mybatis", "read-source.xml#entries", 0, ""));
        var servers = ConcurrentHashMap.<String>newKeySet();
        var primaryServers = ConcurrentHashMap.<String>newKeySet();
        var replica = new ReplicaRead();
        var main = new PrimaryRead();
        try (var pool = Executors.newFixedThreadPool(24)) {
            var tasks = new ArrayList<Callable<Void>>();
            for (int i = 0; i < 96; i++) {
                boolean strong = i % 4 == 0;
                tasks.add(() -> {
                    try (var frame = new TechnicalFrame("entries", GeneratedServiceKind.ATOMIC_QUERY, new Object[0], null, false)) {
                        TechnicalService selector = strong ? main : replica;
                        selector.handle(frame.before(TechnicalFrame.validate(selector, false, true, false)));
                        try (var lease = ReadSource.open(frame.enterBody(), () -> repository)) {
                            var rows = new ArrayList<Entry>();
                            query.fill(lease.repository(), Map.of("code", "A"), rows, true, Entry.class);
                            assertEquals(1, rows.size());
                            assertEquals(strong ? 2 : 1, rows.getFirst().getAmount().intValue());
                            (strong ? primaryServers : servers).add(rows.getFirst().getNote());
                        }
                    }
                    return null;
                });
            }
            for (var result : pool.invokeAll(tasks)) result.get();
        }
        assertEquals(2, servers.size());
        assertEquals(1, primaryServers.size());
        assertTrue(Collections.disjoint(servers, primaryServers));
    }
}
