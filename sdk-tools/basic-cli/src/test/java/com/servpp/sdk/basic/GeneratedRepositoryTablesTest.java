package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.CompositeObjectId;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule;
import com.servpp.service.repository.RepositoryParticipantSnapshots;
import com.servpp.service.repository.RepositoryReads;
import com.servpp.service.repository.TestWriteRule;
import com.servpp.service.repository.TestWriteSession;
import com.servpp.service.repository.RowValues;
import com.servpp.service.repository.TableOps;
import static com.servpp.service.repository.SqlIdentifiers.render;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.ParticipantIdentity;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import javax.tools.ToolProvider;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * The repository on the generated per-entity tables (S3), against H2: the tables, DDL and typed accessors come from
 * the generator for one S++/APP sample, nothing from an ad hoc catalog. Replaces the stage-1 tests of the deleted
 * generic JDBC table reader/writer.
 */
public class GeneratedRepositoryTablesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain vault;
            Role Account short account, accounts { String email; }
            Contract Agreement short agreement, agreements { String receipt; Account holder; }
            Contract Registration short registration, registrations { Account buyer; int extensions; }
            Contract Extension short extension, extensions { Registration trial; int number; int months; }
            Role Evidence short evidence, evidences { String code; decimal(40,25) decimalValue; decimal(45,0) integerValue;
                int countValue; int? optionalCount; decimal(12,2)? optionalAmount;
            }
            Role Failure short failure, failures { String reason; String cause; }
            Role Record short record, records { String code; String reason; Failure[] attempts; }
            Role Fact short fact, facts { String code; String groupName; }
            Role NativeFact short nativeFact, nativeFacts { String code; int sequence; String groupKey; String payload; }
            Entity Product short product, products { String productId; String name; }
            Role Goods short goods, goodsLines { String skuId; Product product; decimal(10,2) salePrice; }
            Role Inventory short inventory, inventories { String storeName; Goods goods; int availableQty; int safeQty; }
            Enum AccountKind { FALLBACK:other, PUBLIC:"02","04","06","25","42","62" }
            Role WireAccount short wireAccount, wireAccounts { String accountNumber; AccountKind accountType; }
            """;

    private static final String APP = """
            domain vault;
            %3$s
            tables entities {
                table PRODUCT(Product) { primarykey(Product.productId); index byName(Product.name); }
            }
            tables roles {
                table ACCOUNTS(Account) { %2$s primarykey notnull String %1$s; identity independent; }
                table EVIDENCE(Evidence) { primarykey(Evidence.code); }
                table RECORDS(Record) { primarykey(Record.code); }
                table FACTS(Fact) { primarykey(Fact.code); index byGroup(Fact.groupName); }
                table NATIVE_FACTS(NativeFact) { primarykey(NativeFact.code, NativeFact.sequence); index byGroupKey(NativeFact.groupKey); }
                table GOODS(Goods) { primarykey(Goods.skuId); foreignkey(Goods.product) references Product; index goodsByProduct(Goods.product); }
                table WIRE_ACCOUNTS(WireAccount) { primarykey(WireAccount.accountNumber); }
                table INVENTORY(Inventory) { primarykey(Inventory.storeName, Inventory.goods); foreignkey(Inventory.goods) references Goods; index inventoryByGoods(Inventory.goods); }
            }
            tables contracts {
                table AGREEMENTS(Agreement) { %2$s primarykey(Agreement.receipt); foreignkey(Agreement.holder) references Account; index byHolder(Agreement.holder); }
                table REGISTRATIONS(Registration) { %2$s primarykey(Registration.buyer); foreignkey(Registration.buyer) references Account; }
                table EXTENSIONS(Extension) { %2$s primarykey(Extension.trial, Extension.number); foreignkey(Extension.trial) references Registration; }
            }
            """;

    private final ObjectMapper json = new ObjectMapper();
    private URLClassLoader loader;
    private ClassLoader previousLoader;
    private DriverManagerJdbcDataSource source;
    private AppDdlCatalog catalog;
    private List<TableOps> tables;
    private String platformKey = "accountRowId";

    @After public void close() throws Exception {
        if (loader != null) {
            Thread.currentThread().setContextClassLoader(previousLoader);
            loader.close();
        }
    }

    /** Generates the sample, compiles it, creates the tables from the emitted DDL on a fresh H2 database. */
    private JdbcObjectRepository generate(boolean snapshotConcurrency) throws Exception {
        return generate(snapshotConcurrency, new DriverManagerJdbcDataSource("org.h2.Driver",
                "jdbc:h2:mem:generated_tables_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;QUERY_STATISTICS=TRUE", null, null));
    }

    private JdbcObjectRepository generate(boolean snapshotConcurrency, DriverManagerJdbcDataSource dataSource) throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("vault.spp"), SPP);
        Files.writeString(input.resolve("vault.app"), APP.formatted(platformKey, snapshotConcurrency ? "concurrency: snapshot;" : "",
                snapshotConcurrency ? "transactions { mode: LOCAL; resource: vaultResource; }" : ""));
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        loadTables(output, "vault", "VaultTables");
        source = dataSource;
        TableOps.createTables(source, tables);
        try (var stream = Files.newInputStream(appDdl(output))) {
            catalog = AppDdlCatalog.fromProperties(stream);
        }
        return repository();
    }

    private void loadTables(Path output, String domain, String className) throws Exception {
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));
        loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader());
        previousLoader = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(loader);
        var type = loader.loadClass("com.servpp.generated." + domain + ".repo." + className);
        @SuppressWarnings("unchecked") var generated = (List<TableOps>) type.getMethod("tables")
                .invoke(type.getConstructor().newInstance());
        tables = generated;
    }

    private static Path appDdl(Path output) throws Exception {
        try (var files = Files.walk(output.resolve("src/main/resources"))) {
            return files.filter(file -> file.getFileName().toString().equals("app-ddl.properties")).findFirst().orElseThrow();
        }
    }

    private JdbcObjectRepository repository() {
        var store = new JdbcObjectSnapshotStore(source, value -> json.valueToTree(value).toString());
        return new JdbcObjectRepository(store, json).useAppDdlCatalog(catalog).useTables(tables);
    }

    @Test public void versionColumnUpgradeIsSkippedWhenTheColumnAlreadyExists() throws Exception {
        generate(false);
        versionColumnScenario();
    }

    @FunctionalInterface private interface Scenario { void run() throws Exception; }

    /** Runs a scenario on PostgreSQL (a throw-away schema of SPP_TS_TEST_DATABASE_URL); skipped when it is not set. */
    private void onPostgres(Scenario scenario) throws Exception {
        inPostgresSchema(() -> {
            generate(false, source);
            scenario.run();
        });
    }

    private void inPostgresSchema(Scenario scenario) throws Exception {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        org.junit.Assume.assumeTrue("SPP_TS_TEST_DATABASE_URL not set", url != null);
        var uri = java.net.URI.create(url);
        String jdbc = "jdbc:postgresql://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + uri.getPath();
        String schema = "vc_" + UUID.randomUUID().toString().replace("-", "");
        String user = uri.getUserInfo() == null ? null : uri.getUserInfo().split(":")[0];
        String password = uri.getUserInfo() == null || !uri.getUserInfo().contains(":") ? null : uri.getUserInfo().split(":", 2)[1];
        source = new DriverManagerJdbcDataSource("org.postgresql.Driver", jdbc + "?currentSchema=" + schema, user, password);
        try (var connection = new DriverManagerJdbcDataSource("org.postgresql.Driver", jdbc, user, password).getConnection();
             var statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
        }
        try {
            scenario.run();
        } finally {
            try (var connection = new DriverManagerJdbcDataSource("org.postgresql.Driver", jdbc, user, password).getConnection();
                 var statement = connection.createStatement()) {
                statement.execute("drop schema " + schema + " cascade");
            }
        }
    }

    // Keep the Shelf foreign key and let the compiler infer SPP_BLOCK for Shelf.blocks.
    private Path exportRacks() throws Exception {
        Path fixture = Path.of("src/test/resources/openshelf-fk-single");
        Path input = temporary.newFolder().toPath();
        Files.copy(fixture.resolve("racks.spp"), input.resolve("racks.spp"));
        Files.copy(fixture.resolve("racks.phy"), input.resolve("racks.phy"));
        Files.writeString(input.resolve("racks.app"), Files.readString(fixture.resolve("racks.app"))
                .replace("table RACKS(Rack) { primarykey(Rack.site); }",
                        "table RackRows(Rack) { primarykey(Rack.site); index byZone(Rack.zone); }")
                .replace("tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }", ""));
        Path output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--environment", "develop", "--output", output.toString()});
        return output;
    }

    @Test public void exportedDdlUsesRenderedIdentifiers() throws Exception {
        String ddl = Files.readString(exportRacks().resolve("openapi/sql/racks/ddl.sql"));
        for (String table : List.of("RackRows", "SHELVES", "SPP_BLOCK")) {
            assertTrue(ddl, ddl.contains("drop table " + render(table) + ";"));
            assertTrue(ddl, ddl.contains("create table " + render(table) + " ("));
            assertTrue(ddl, ddl.contains("constraint " + render("pk_" + table) + " primary key"));
        }
        assertTrue(ddl, ddl.contains("spp_version BIGINT NOT NULL DEFAULT 0"));
        assertTrue(ddl, ddl.contains(render("blockNo") + " VARCHAR"));
        assertTrue(ddl, ddl.contains("primary key (" + render("SPP_OWNER") + "," + render("pos") + ")"));
        assertTrue(ddl, ddl.contains("create index " + render("RackRows_byZone") + " on "
                + render("RackRows") + " (" + render("zone") + ")"));
        assertTrue(ddl, ddl.contains("constraint " + render("fk_SHELVES_0") + " foreign key ("
                + render("rack_site") + ") references " + render("RackRows") + " (" + render("site") + ")"));
    }

    @Test public void nativeStartupKeepsExistingPostgresRevisions() throws Exception {
        inPostgresSchema(() -> {
            loadTables(exportRacks(), "racks", "RacksTables");
            tables.forEach(table -> table.attach(null, "snapshots"));
            // Freeze the old runtime layout independently of the DDL under test.
            sql("""
                    create table "RACKROWS" ("SITE" varchar(50) primary key, "ZONE" varchar(50),
                        "CAP" bigint, spp_version bigint default 0 not null);
                    create index "RACKROWS_BYZONE" on "RACKROWS" ("ZONE");
                    insert into "RACKROWS" values ('A', 'east', 10, 7), ('B', 'north', 11, 9);
                    """);
            TableOps.createTables(source, tables);
            assertEquals(1, count("select count(*) from information_schema.columns where table_schema=current_schema()"
                    + " and table_name='RACKROWS' and lower(column_name)='spp_version'"));
            assertEquals(2, count("select count(*) from pg_indexes where schemaname=current_schema() and tablename='RACKROWS'"));
            try (var connection = source.getConnection()) {
                var racks = tables.stream().filter(t -> t.businessType().equals("Rack")).findFirst().orElseThrow();
                var rows = racks.allRows(connection);
                assertEquals(List.of("7", "9"), rows.stream().map(row -> row.revision()).sorted().toList());
                var row = rows.stream().filter(r -> "7".equals(r.revision())).findFirst().orElseThrow();
                Object value = racks.create();
                racks.populate(row, value);
                set(value, "zone", "west");
                assertTrue(racks.updateVersioned(connection, row.id(), value, 7L));
                assertEquals("8", queryString("select spp_version from \"RACKROWS\" where \"SITE\"='A'"));
            }
        });
    }

    @Test public void nativeStartupRefusesAParallelVersionColumnOnPostgres() throws Exception {
        inPostgresSchema(() -> {
            loadTables(exportRacks(), "racks", "RacksTables");
            sql("create table \"RACKROWS\" (\"SPP_VERSION\" bigint not null)");
            var failure = assertThrows(IllegalStateException.class, () -> TableOps.createTables(source, tables));
            assertTrue(failure.getMessage(), failure.getMessage().contains("user-guide.md"));
            assertEquals(1, count("select count(*) from information_schema.columns where table_schema=current_schema()"
                    + " and table_name='RACKROWS'"));
        });
    }

    @Test public void nativeTablesUseTheExportedSchemaOnPostgres() throws Exception {
        inPostgresSchema(() -> {
            Path output = exportRacks();
            loadTables(output, "racks", "RacksTables");
            tables.forEach(table -> table.attach(null, "snapshots"));
            String ddl = Files.readString(output.resolve("openapi/sql/racks/ddl.sql"));
            // Fresh schema: omit only the destructive reset statements.
            sql(ddl.replaceAll("(?m)^drop table .+;$", ""));
            // Seed the actual exported relations, even if PostgreSQL folded their names.
            String tableName = "select quote_ident(tablename) from pg_tables where schemaname=current_schema() and upper(tablename)=";
            String rack = queryString(tableName + "'RACKROWS'");
            String block = queryString(tableName + "'SPP_BLOCK'");
            sql("insert into " + rack + " values (0, 'A', 'east', 10)");
            sql("insert into " + block + " values (0, 'A', 'B1', 1, 7)");
            TableOps.createTables(source, tables);
            for (String name : List.of("RACKROWS", "SHELVES", "SPP_BLOCK")) {
                assertEquals(name, 1, count("select count(*) from pg_tables where schemaname=current_schema()"
                        + " and upper(tablename)='" + name + "'"));
            }
            assertEquals(1, count("select count(*) from pg_indexes where schemaname=current_schema()"
                    + " and tablename='RACKROWS' and indexdef like '%(\"ZONE\")'"));
            try (var connection = source.getConnection()) {
                var racks = tables.stream().filter(t -> t.businessType().equals("Rack")).findFirst().orElseThrow();
                var blocks = tables.stream().filter(t -> t.businessType().equals("Block")).findFirst().orElseThrow();
                var row = racks.allRows(connection).getFirst();
                assertEquals("east", row.columns().get("zone"));
                assertEquals("B1", blocks.allRows(connection).getFirst().columns().get("blockNo"));
                Object value = racks.create();
                racks.populate(row, value);
                set(value, "zone", "west");
                assertTrue(racks.updateVersioned(connection, row.id(), value, 0L));
                assertEquals("1", racks.allRows(connection).getFirst().revision());
            }
        });
    }

    @Test public void versionColumnUpgradeIsSkippedWhenTheColumnAlreadyExistsOnPostgres() throws Exception {
        onPostgres(this::versionColumnScenario);
    }

    @Test public void sameNamedRelationsOfAnotherSchemaDoNotHideTheUpgradeOrTheIndex() throws Exception {
        generate(false);
        otherSchemaScenario();
    }

    @Test public void sameNamedRelationsOfAnotherSchemaDoNotHideTheUpgradeOrTheIndexOnPostgres() throws Exception {
        onPostgres(this::otherSchemaScenario);
    }

    /** The metadata lookup is limited to the current schema: another schema's EVIDENCE / FACTS must not count. */
    private void otherSchemaScenario() throws Exception {
        var subject = tables.stream().filter(table -> table.name().equals("EVIDENCE") || table.name().equals("FACTS")).toList();
        String otherSchema = "other_schema_" + UUID.randomUUID().toString().replace("-", "");
        try {
            sql("create schema " + otherSchema);
            sql("create table " + otherSchema + ".\"EVIDENCE\" (code varchar(50) primary key, spp_version bigint default 0 not null)");
            sql("create view " + otherSchema + ".\"FACTS\" as select code, spp_version from " + otherSchema + ".\"EVIDENCE\"");
            sql("drop table \"EVIDENCE\"");
            sql("drop table \"FACTS\"");
            sql("create table \"EVIDENCE\" (code varchar(50) primary key)");   // old table: no version column

            TableOps.createTables(source, subject);

            sql("insert into \"EVIDENCE\" (code, spp_version) values ('mine', 3)");   // upgraded although another schema has the column
            try (var connection = source.getConnection();
                 var indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), connection.getSchema(), "FACTS", false, false)) {
                boolean found = false;
                while (indexes.next()) {
                    String index = indexes.getString("INDEX_NAME");
                    found |= index != null && index.toLowerCase(Locale.ROOT).contains("bygroup");
                }
                assertTrue("the index of FACTS is created", found);
            }
        } finally {
            sql("drop schema if exists " + otherSchema + " cascade");
        }
    }

    /** Regression: an existing version column means the upgrade statement is not run (3343cda5 made it fail on a relation that cannot be altered). */
    private void versionColumnScenario() throws Exception {
        var subject = tables.stream().filter(table -> table.name().equals("EVIDENCE") || table.name().equals("FACTS")).toList();
        assertEquals(2, subject.size());
        sql("drop table \"EVIDENCE\"");
        sql("drop table \"FACTS\"");
        sql("create table LEGACY_EVIDENCE (code varchar(50) primary key, revision bigint not null)");
        sql("insert into LEGACY_EVIDENCE values ('external', 7)");
        sql("create view \"EVIDENCE\" as select code, revision as spp_version from LEGACY_EVIDENCE");
        sql("create view \"FACTS\" as select code, revision as spp_version from LEGACY_EVIDENCE");

        // the view that declares an index is not supported as an APP table: still a loud failure (only EVIDENCE has none)
        assertThrows(IllegalStateException.class, () -> TableOps.createTables(source, subject));
        var evidenceOnly = subject.stream().filter(table -> table.name().equals("EVIDENCE")).toList();
        TableOps.createTables(source, evidenceOnly);   // no ALTER on the existing view
        try (var connection = source.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select spp_version from \"EVIDENCE\" where code = 'external'")) {
            assertTrue(rows.next());
            assertEquals(7L, rows.getLong(1));
        }

        // plain tables that already have the column (FACTS with its index): running the DDL again is a no-op
        sql("drop view \"EVIDENCE\"");
        sql("drop view \"FACTS\"");
        TableOps.createTables(source, subject);
        TableOps.createTables(source, subject);

        // a table without the column still gets it
        sql("drop table \"EVIDENCE\"");
        sql("create table \"EVIDENCE\" (code varchar(50) primary key)");
        TableOps.createTables(source, subject);
        sql("insert into \"EVIDENCE\" (code, spp_version) values ('upgraded', 2)");

        // a relation that lacks the column and cannot be altered still fails loudly
        sql("drop table \"EVIDENCE\"");
        sql("create view \"EVIDENCE\" as select code from LEGACY_EVIDENCE");
        assertThrows(IllegalStateException.class, () -> TableOps.createTables(source, subject));
    }

    // ----- exact numerics (was ExactNativeNumericReadTest)

    @Test public void exactDecimalAndWideIntegerColumnsReadExactly() throws Exception {
        var repository = generate(false);
        sql("insert into EVIDENCE (code, decimalValue, integerValue) values ('one', 100.0000000000000000000000001, 999999999999999999999999999999999999999999)");
        Object evidence = repository.find("Evidence", "one", model("Evidence")).orElseThrow();
        assertEquals(new BigDecimal("100.0000000000000000000000001"), ((BigDecimal) get(evidence, "decimalValue")).stripTrailingZeros());
        assertEquals(0, new BigDecimal("999999999999999999999999999999999999999999").compareTo((BigDecimal) get(evidence, "integerValue")));
        // the generated writers convert through RowValues: exact BigInteger, a fraction is rejected
        assertEquals(new BigInteger("999999999999999999999999999999999999999999"),
                RowValues.of("999999999999999999999999999999999999999999", BigInteger.class));
        assertThrows(ArithmeticException.class, () -> RowValues.of("1.5", BigInteger.class));
    }

    @Test public void missingNumbersFollowTheirDeclarationsOnTheWireAndInStoredRows() throws Exception {
        var repository = generate(false);
        Class<?> type = model("Evidence");
        for (var mapper : List.of(json, com.servpp.service.interfaces.DecimalJson.configure(json))) {
            for (String input : List.of("{}", "{\"countValue\":null,\"decimalValue\":null,\"optionalCount\":null,\"optionalAmount\":null}")) {
                Object value = mapper.readValue(input, type);
                assertMissingNumbers(value);
                var output = mapper.valueToTree(value);
                assertTrue(output.required("optionalAmount").isNull());
                assertTrue(output.required("optionalCount").isNull());
                assertTrue(output.required("decimalValue").isNumber());
                assertTrue(output.required("countValue").isNumber());
            }
            Object supplied = mapper.readValue("{\"optionalCount\":0,\"optionalAmount\":2.50}", type);
            assertEquals(0, get(supplied, "optionalCount"));
            assertEquals(new BigDecimal("2.50"), get(supplied, "optionalAmount"));
        }
        sql("insert into EVIDENCE (code) values ('missing')");
        assertMissingNumbers(repository.require("Evidence", "missing", type));
        sql("insert into EVIDENCE (code, optionalCount, optionalAmount) values ('given', 0, 2.50)");
        Object stored = repository.require("Evidence", "given", type);
        assertEquals(0, get(stored, "optionalCount"));
        assertEquals(0, new BigDecimal("2.50").compareTo((BigDecimal) get(stored, "optionalAmount")));
    }

    private void assertMissingNumbers(Object value) throws Exception {
        assertEquals(0, get(value, "countValue"));
        assertEquals(BigDecimal.ZERO, get(value, "decimalValue"));
        assertNull(get(value, "optionalCount"));
        assertNull(get(value, "optionalAmount"));
    }

    // ----- nested private identities (was IndependentRoleAssociationTest)

    @Test public void ordinaryAndCompositeKeysCanContainNestedPrivateIdentities() throws Exception {
        var repository = generate(false);
        Object first = insertAccount(repository), second = insertAccount(repository);
        String firstId = identity(first, "Account"), secondId = identity(second, "Account");
        Object trial = newModel("Registration"), other = newModel("Registration");
        set(trial, "buyer", first);
        set(other, "buyer", second);
        var registrationKeys = List.of("buyer.@storageIdentity");
        write(repository, TestWriteRule.Operation.INSERT, "Registration", registrationKeys, trial);
        write(repository, TestWriteRule.Operation.INSERT, "Registration", registrationKeys, other);
        Object loaded = repository.require("Registration", firstId, model("Registration"));
        set(loaded, "extensions", 1);
        write(repository, TestWriteRule.Operation.UPDATE, "Registration", registrationKeys, loaded);
        assertEquals(1, ((Number) get(repository.require("Registration", firstId, model("Registration")), "extensions")).intValue());
        assertEquals(0, ((Number) get(repository.require("Registration", secondId, model("Registration")), "extensions")).intValue());

        // the emitted read of a participant keyed by a nested private identity
        var rule = new HydrationRule("find", 0, "Registration", "buyer.@storageIdentity", "@participant:0:", null, true, "APP_DDL_PRIMARY_KEY").asOptional();
        var reads = new RepositoryReads(() -> repository, null);
        var plans = List.of(new RepositoryReads.Plan(rule, List.of(a -> {
            Object buyer = a == null ? null : get(a, "buyer");
            return buyer == null ? null : RepositoryParticipantSnapshots.objectIdentity(buyer, buyer.getClass().getSimpleName()).orElse(null);
        }), null, null));
        Object selection = newModel("Registration");
        set(selection, "buyer", first);
        reads.hydrate(plans, new Object[]{selection});
        assertEquals(1, ((Number) get(selection, "extensions")).intValue());
        assertTrue(ParticipantIdentity.isIdentified(selection));
        Object missing = newModel("Registration"), stranger = newModel("Account");
        set(stranger, "email", get(first, "email"));
        set(missing, "buyer", stranger);
        reads.hydrate(plans, new Object[]{missing});
        assertFalse(ParticipantIdentity.isIdentified(missing));

        var guarded = new TestWriteRule(TestWriteRule.Operation.UPDATE, 0, "Registration", registrationKeys,
                new TestWriteRule.VersionCheck(0, "extensions", "extensions", true));
        transaction(() -> TestWriteSession.prepare(() -> repository, List.of(guarded), new Object[]{loaded}).persist());
        assertEquals(2, ((Number) get(repository.require("Registration", firstId, model("Registration")), "extensions")).intValue());
        set(loaded, "buyer", second);
        try {
            transaction(() -> TestWriteSession.prepare(() -> repository, List.of(guarded), new Object[]{loaded}).persist());
            fail();
        } catch (IllegalStateException expected) {
            assertEquals("PERSISTENCE_IDENTITY_CHANGED", expected.getMessage());
        }
        set(loaded, "buyer", first);
        assertEquals(0, ((Number) get(repository.require("Registration", secondId, model("Registration")), "extensions")).intValue());

        Object extension = newModel("Extension");
        set(extension, "trial", loaded);
        set(extension, "number", 1);
        set(extension, "months", 1);
        var extensionKeys = List.of("trial.buyer.@storageIdentity", "number");
        write(repository, TestWriteRule.Operation.INSERT, "Extension", extensionKeys, extension);
        String extensionId = CompositeObjectId.encode(List.of(firstId, "1"));
        transaction(() -> {
            assertEquals(1, repository.findByForUpdate("Extension", List.of("trial.buyer.@storageIdentity"), List.of(firstId), model("Extension")).size());
            assertTrue(repository.findByForUpdate("Extension", List.of("trial.buyer.@storageIdentity"), List.of(secondId), model("Extension")).isEmpty());
            assertEquals(1, repository.findByForUpdate("Extension", List.of("trial.buyer." + platformKey), List.of(firstId), model("Extension")).size());
            assertEquals(1, repository.findByForUpdate("Account", List.of("@storageIdentity"), List.of(firstId), model("Account")).size());
        });
        var reopened = repository();
        Object reread = reopened.require("Extension", extensionId, model("Extension"));
        set(reread, "months", 2);
        write(reopened, TestWriteRule.Operation.UPDATE, "Extension", extensionKeys, reread);
        assertEquals(2, ((Number) get(repository.require("Extension", extensionId, model("Extension")), "months")).intValue());
        write(reopened, TestWriteRule.Operation.DELETE, "Extension", extensionKeys, reread);
        write(repository, TestWriteRule.Operation.DELETE, "Registration", registrationKeys, loaded);
        assertTrue(repository.find("Extension", extensionId).isEmpty());
        assertTrue(repository.find("Registration", firstId).isEmpty());
        assertTrue(repository.find("Registration", secondId).isPresent());
        Object unknown = newModel("Registration"), unknownBuyer = newModel("Account");
        set(unknownBuyer, "email", get(first, "email"));
        set(unknown, "buyer", unknownBuyer);
        try {
            write(repository, TestWriteRule.Operation.INSERT, "Registration", registrationKeys, unknown);
            fail();
        } catch (IllegalStateException expected) {
            assertEquals("PERSISTENCE_READ_IDENTITY_REQUIRED", expected.getMessage());
        }
    }

    @Test public void snapshotContractKeysEncodeNestedPrivateIdentitiesAsMetadata() throws Exception {
        var repository = generate(true);
        Object account = insertAccount(repository);
        String id = identity(account, "Account");
        Object registration = newModel("Registration");
        set(registration, "buyer", account);
        write(repository, TestWriteRule.Operation.INSERT, "Registration", List.of("buyer.@storageIdentity"), registration);
        // the generated reference form of a queried contract: its key column buyer_<key> resolved at generation time
        var registrations = tables.stream().filter(table -> table.businessType().equals("Registration")).findFirst().orElseThrow();
        assertEquals(java.util.Map.of("buyer", java.util.Map.of("$sppStorageIdentity", java.util.Map.of("type", "Account", "id", id))),
                registrations.referenceKeys(registration));
        Object extension = newModel("Extension");
        set(extension, "trial", registration);
        set(extension, "number", 1);
        set(extension, "months", 1);
        write(repository, TestWriteRule.Operation.INSERT, "Extension", List.of("trial.buyer.@storageIdentity", "number"), extension);
        var stored = json.readTree(repository.getStore().find("Extension", CompositeObjectId.encode(List.of(id, "1"))).orElseThrow().payloadJson());
        assertEquals(stored.toString(), id, stored.path("trial").path("buyer").path("$sppStorageIdentity").path("id").asText());
        assertFalse(stored.toString(), stored.toString().contains("@storageIdentity"));
        // a reference to a contract with a query service keeps its key only: no fact of the private performer
        assertFalse(stored.toString(), stored.toString().contains("same@example.test"));
        // the private identity is metadata, never a business fact of the snapshot
        assertFalse(stored.toString(), stored.path("trial").path("buyer").has(platformKey));
    }

    @Test public void platformKeysContainingUnderscoresAlsoRoundTrip() throws Exception {
        platformKey = "account_row_id";
        nativeAssociationsDistinguishSameContactAndRestorePrivateIdentity();
    }

    @Test public void nativeAssociationsDistinguishSameContactAndRestorePrivateIdentity() throws Exception {
        var repository = generate(false);
        String foreignKey = "holder_" + platformKey.toLowerCase(Locale.ROOT);
        Object first = insertAccount(repository), second = insertAccount(repository);
        String firstId = identity(first, "Account"), secondId = identity(second, "Account");
        assertNotEquals(firstId, secondId);
        Object a = newModel("Agreement"), b = newModel("Agreement");
        set(a, "receipt", "A");
        set(a, "holder", first);
        set(b, "receipt", "B");
        set(b, "holder", second);
        transaction(() -> {
            repository.insert("Agreement", "A", a);
            repository.insert("Agreement", "B", b);
        });
        assertEquals(firstId, queryString("select " + foreignKey + " from AGREEMENTS where receipt = 'A'"));
        var reopened = repository();
        assertEquals(List.of("A"), receipts(reopened.findBy("Agreement", foreignKey, firstId, model("Agreement"))));
        assertEquals(List.of("B"), receipts(reopened.findBy("Agreement", foreignKey, secondId, model("Agreement"))));

        // the emitted collection read keyed by the private identity of another participant
        var rule = new HydrationRule("find", "Agreement", List.of(new HydrationRule.KeyTarget(0, "Account", "@storageIdentity",
                "holder." + platformKey)), "@participant:1:", null, true, "SPP_KEY_PARTICIPANT");
        var reads = new RepositoryReads(() -> reopened, null);
        var plans = List.of(new RepositoryReads.Plan(rule, java.util.Collections.singletonList(null), model("Agreement"), null));
        var matches = new ArrayList<Object>();
        reads.hydrate(plans, new Object[]{first, matches});
        assertEquals(List.of("A"), receipts(matches));
        Object unknown = newModel("Account");
        set(unknown, "email", get(first, "email"));
        matches.clear();
        reads.hydrate(plans, new Object[]{unknown, matches});
        assertTrue(matches.isEmpty());

        Object read = reopened.find("Agreement", "A", model("Agreement")).orElseThrow();
        assertEquals(firstId, identity(get(read, "holder"), "Account"));
        assertFalse(json.writeValueAsString(read).contains(firstId));
        assertFalse(json.writeValueAsString(read).contains(platformKey));
    }

    // ----- long facts (was ParticipantSnapshotJdbcTest)

    @Test public void longFactsAndTypedCollectionsRoundTrip() throws Exception {
        var repository = generate(false);
        String reason = "详细失败信息".repeat(1000);
        Object failure = newModel("Failure");
        set(failure, "reason", reason);
        set(failure, "cause", "first".repeat(100) + "second".repeat(100));
        Object record = newModel("Record");
        set(record, "code", "REC-1");
        set(record, "reason", "first attempt failed");
        set(record, "attempts", new ArrayList<>(List.of(failure)));
        transaction(() -> repository.save("Record", "REC-1", record));
        Object read = repository.require("Record", "REC-1", model("Record"));
        assertEquals("first attempt failed", get(read, "reason"));
        var attempts = (List<?>) get(read, "attempts");
        assertEquals(1, attempts.size());
        assertEquals(reason, get(attempts.get(0), "reason"));
        assertEquals(get(failure, "cause"), get(attempts.get(0), "cause"));
        set(record, "reason", "retried");
        set(record, "attempts", new ArrayList<>());
        transaction(() -> repository.save("Record", "REC-1", record));
        Object cleared = repository.require("Record", "REC-1", model("Record"));
        assertEquals("retried", get(cleared, "reason"));
        var none = (List<?>) get(cleared, "attempts");
        assertTrue(none == null || none.isEmpty());
    }

    // ----- collection reads and history (was RepositoryQueryScopeTest)

    @Test public void collectionReadsReturnTheRequestedTypeInKeyOrder() throws Exception {
        var repository = generate(false);
        sql("insert into FACTS (code, groupName) values ('b', 'wanted'), ('a', 'wanted'), ('c', 'other')");
        var fact = model("Fact");
        assertEquals(List.of("a", "b", "c"), codes(repository.findAll("Fact", fact)));
        assertEquals(List.of("a", "b"), codes(repository.findBy("Fact", "groupName", "wanted", fact)));
        assertTrue(repository.findBy("Fact", "groupName", "absent", fact).isEmpty());
        assertEquals(List.of("a"), codes(repository.findBy("Fact", List.of("groupName", "code"), List.of("wanted", "a"), fact)));
    }

    @Test public void historyListingKeepsVersionsWhileRepositoriesReadCurrentFacts() throws Exception {
        var repository = generate(false);
        var store = repository.getStore();
        store.save("TransactionSnapshot", "trace", Map.of("code", "first", "groupName", "history"));
        store.save("TransactionSnapshot", "trace", Map.of("code", "latest", "groupName", "history"));
        assertEquals(2, store.findByType("TransactionSnapshot").size());
        assertEquals(1, store.findCurrentByType("TransactionSnapshot").size());
        assertEquals(List.of("latest"), codes(repository.findAll("TransactionSnapshot", model("Fact"))));
    }

    @Test public void compositeKeyReadsSelectByKeyPrefixAndFullRows() throws Exception {
        var repository = generate(false);
        sql("insert into NATIVE_FACTS (code, sequence, groupKey, payload) values ('a', 2, 'wanted', 'large payload'), "
                + "('a', 1, 'wanted', 'large payload'), ('b', 1, 'other', 'other payload')");
        var type = model("NativeFact");
        String first = CompositeObjectId.encode(List.of("a", 1)), second = CompositeObjectId.encode(List.of("a", 2));
        assertEquals(List.of("a:1", "a:2", "b:1"), sequenced(repository.findAll("NativeFact", type)));
        assertEquals(List.of("a:1", "a:2"), sequenced(repository.findBy("NativeFact", "groupKey", "wanted", type)));
        assertEquals(List.of("a:2"), sequenced(repository.findBy("NativeFact", List.of("groupKey", "sequence"), List.of("wanted", 2), type)));
        assertTrue(repository.findBy("NativeFact", "groupKey", "absent", type).isEmpty());
        Object fact = repository.find("NativeFact", second, type).orElseThrow();
        assertEquals("wanted", get(fact, "groupKey"));
        assertEquals(2, ((Number) get(fact, "sequence")).intValue());
        assertTrue(repository.find("NativeFact", first, type).isPresent());
    }

    // ----- mapped enum codes (was BasicCompilerTest.verifyMappedEnumStorage)

    @Test public void mappedEnumsStoreTheirCanonicalCodeAndReadEveryAlias() throws Exception {
        var repository = generate(false);
        var kind = loader.loadClass("com.servpp.generated.vault.model.AccountKind");
        Object publicMember = kind.getField("PUBLIC").get(null);
        Object account = newModel("WireAccount");
        set(account, "accountNumber", "CANONICAL");
        set(account, "accountType", publicMember);
        transaction(() -> repository.save("WireAccount", "CANONICAL", account));
        sql("insert into WIRE_ACCOUNTS (accountNumber, accountType) values ('LEGACY', '62')");
        Object unknown = json.readValue("\"XY901\"", kind);
        Object other = newModel("WireAccount");
        set(other, "accountNumber", "UNKNOWN");
        set(other, "accountType", unknown);
        transaction(() -> repository.save("WireAccount", "UNKNOWN", other));
        var type = model("WireAccount");
        for (String id : List.of("CANONICAL", "LEGACY"))
            assertSame(publicMember, get(repository.find("WireAccount", id, type).orElseThrow(), "accountType"));
        assertEquals(unknown, get(repository.find("WireAccount", "UNKNOWN", type).orElseThrow(), "accountType"));
        assertEquals(List.of("CANONICAL"), repository.findBy("WireAccount", "accountType", publicMember, type).stream()
                .map(v -> (String) get(v, "accountNumber")).toList());
        assertEquals(List.of("UNKNOWN"), repository.findBy("WireAccount", "accountType", unknown, type).stream()
                .map(v -> (String) get(v, "accountNumber")).toList());
        assertEquals("02", queryString("select accountType from WIRE_ACCOUNTS where accountNumber = 'CANONICAL'"));
        assertEquals("XY901", queryString("select accountType from WIRE_ACCOUNTS where accountNumber = 'UNKNOWN'"));
    }

    // ----- emitted DDL and physical rows (was JdbcObjectSnapshotStoreTest physical*)

    @Test public void emittedDdlCreatesTablesColumnsAndIndexesAndRowsRoundTrip() throws Exception {
        var repository = generate(false);
        for (String table : List.of("PRODUCT", "GOODS", "INVENTORY", "AGREEMENTS", "REGISTRATIONS", "EXTENSIONS", "ACCOUNTS"))
            assertTrue(table, count("select count(*) from information_schema.tables where upper(table_name) = '" + table + "'") == 1);
        assertTrue(columnExists("GOODS", "product_productid"));
        assertTrue(columnExists("INVENTORY", "goods_skuid"));
        assertTrue(count("select count(*) from information_schema.indexes where upper(table_name) = 'GOODS' and upper(index_name) like '%GOODSBYPRODUCT%'") >= 1);
        assertTrue(count("select count(*) from information_schema.indexes where upper(table_name) = 'INVENTORY' and upper(index_name) like '%INVENTORYBYGOODS%'") >= 1);

        Object product = newModel("Product");
        set(product, "productId", "P-100");
        set(product, "name", "Demo Product");
        Object goods = newModel("Goods"), secondGoods = newModel("Goods");
        set(goods, "skuId", "SKU-100");
        set(goods, "product", product);
        set(goods, "salePrice", new BigDecimal("19.50"));
        set(secondGoods, "skuId", "SKU-200");
        set(secondGoods, "product", product);
        set(secondGoods, "salePrice", new BigDecimal("29.50"));
        Object inventory = newModel("Inventory");
        set(inventory, "storeName", "Main Store");
        set(inventory, "goods", goods);
        set(inventory, "availableQty", 20);
        set(inventory, "safeQty", 3);
        transaction(() -> {
            repository.save("Product", "P-100", product);
            repository.save("Goods", "SKU-100", goods);
            repository.save("Goods", "SKU-200", secondGoods);
            repository.save("Inventory", CompositeObjectId.encode(List.of("Main Store", "SKU-100")), inventory);
        });
        assertEquals("Demo Product", queryString("select name from PRODUCT where productId = 'P-100'"));
        assertEquals("P-100", queryString("select product_productid from GOODS where skuId = 'SKU-100'"));
        assertEquals("Main Store", queryString("select storeName from INVENTORY where goods_skuid = 'SKU-100'"));

        var goodsType = model("Goods");
        assertEquals(List.of("SKU-100", "SKU-200"), skus(repository.findAll("Goods", goodsType)));
        assertEquals(List.of("SKU-100", "SKU-200"), skus(repository.findBy("Goods", "product.productId", "P-100", goodsType)));
        assertEquals(List.of("SKU-100"), skus(repository.findBy("Goods", "skuId", "SKU-100", goodsType)));
        var byStoreGoods = repository.findBy("Inventory", List.of("storeName", "goods.skuId"), List.of("Main Store", "SKU-100"), model("Inventory"));
        assertEquals(1, byStoreGoods.size());
        assertEquals("SKU-100", get(get(byStoreGoods.get(0), "goods"), "skuId"));
        assertEquals(3, ((Number) get(byStoreGoods.get(0), "safeQty")).intValue());

        sql("update PRODUCT set name = 'Typed Product' where productId = 'P-100'");
        assertEquals("Typed Product", get(repository.find("Product", "P-100", model("Product")).orElseThrow(), "name"));
        Object hydrated = newModel("Goods");
        repository.hydrate("Goods", "SKU-100", hydrated);
        assertEquals("P-100", get(get(hydrated, "product"), "productId"));
        assertEquals(0, new BigDecimal("19.5").compareTo((BigDecimal) get(hydrated, "salePrice")));
        Object byComposite = newModel("Inventory");
        repository.hydrate("Inventory", CompositeObjectId.encode(List.of("Main Store", "SKU-100")), byComposite);
        assertEquals("Main Store", get(byComposite, "storeName"));
        assertEquals(3, ((Number) get(byComposite, "safeQty")).intValue());
    }

    // ----- helpers

    private Object insertAccount(JdbcObjectRepository repository) throws Exception {
        Object account = newModel("Account");
        set(account, "email", "same@example.test");
        transaction(() -> TestWriteSession.prepare(() -> repository, List.of(new TestWriteRule(
                TestWriteRule.Operation.INSERT, 0, "Account", List.of("@generatedIdentity"), null)), new Object[]{account}).persist());
        return account;
    }

    private void write(JdbcObjectRepository repository, TestWriteRule.Operation operation, String type, List<String> paths, Object value) {
        transaction(() -> TestWriteSession.prepare(() -> repository, List.of(new TestWriteRule(operation, 0, type, paths, null)),
                new Object[]{value}).persist());
    }

    private void transaction(Runnable work) {
        DeclaredTransactionContext.execute(TransactionMode.AT, () -> {
            try {
                JdbcTransactionScope.execute(source, connection -> { work.run(); return null; });
            } catch (java.sql.SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private static String identity(Object value, String type) {
        return RepositoryParticipantSnapshots.objectIdentity(value, type).orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private <T> Class<T> model(String name) {
        try {
            return (Class<T>) loader.loadClass("com.servpp.generated.vault.model." + name);
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private Object newModel(String name) throws ReflectiveOperationException {
        return model(name).getConstructor().newInstance();
    }

    private static Object get(Object target, String property) {
        try {
            return target.getClass().getMethod("get" + Character.toUpperCase(property.charAt(0)) + property.substring(1)).invoke(target);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void set(Object target, String property, Object value) throws ReflectiveOperationException {
        String name = "set" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
        for (Method method : target.getClass().getMethods())
            if (method.getName().equals(name) && method.getParameterCount() == 1) {
                method.invoke(target, value);
                return;
            }
        throw new NoSuchMethodException(name);
    }

    private static List<String> receipts(List<?> values) { return values.stream().map(v -> (String) get(v, "receipt")).toList(); }
    private static List<String> codes(List<?> values) { return values.stream().map(v -> (String) get(v, "code")).toList(); }
    private static List<String> skus(List<?> values) { return values.stream().map(v -> (String) get(v, "skuId")).toList(); }
    private static List<String> sequenced(List<?> values) {
        return values.stream().map(v -> get(v, "code") + ":" + get(v, "sequence")).toList();
    }

    private void sql(String statement) throws Exception {
        try (var connection = source.getConnection(); var s = connection.createStatement()) {
            s.execute(statement);
        }
    }

    private String queryString(String query) throws Exception {
        try (var connection = source.getConnection(); var s = connection.createStatement(); var rows = s.executeQuery(query)) {
            assertTrue(query, rows.next());
            return rows.getString(1);
        }
    }

    private int count(String query) throws Exception {
        try (var connection = source.getConnection(); var s = connection.createStatement(); var rows = s.executeQuery(query)) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private boolean columnExists(String table, String column) throws Exception {
        return count("select count(*) from information_schema.columns where upper(table_name) = '" + table
                + "' and upper(column_name) = '" + column.toUpperCase(Locale.ROOT) + "'") == 1;
    }
}
