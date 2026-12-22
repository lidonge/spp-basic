package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** APP key {@code readCache: invocation} (A-450): off = the generated output is byte-identical; on = one line per table. */
public class GeneratedReadCacheKeyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain vault;
            Entity Product short product, products { String productId; String name; }
            Entity Shelf short shelf, shelves { String shelfId; String label; }
            """;

    private static final String APP = """
            domain vault;
            tables entities {
                table PRODUCT(Product) { %s primarykey(Product.productId); }
                table SHELF(Shelf) { primarykey(Shelf.shelfId); }
            }
            """;

    private Map<String, String> generate(String productKeys) throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("vault.spp"), SPP);
        Files.writeString(input.resolve("vault.app"), APP.formatted(productKeys));
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        var files = new TreeMap<String, String>();
        try (var walk = Files.walk(output)) {
            for (Path file : walk.filter(Files::isRegularFile).toList())
                if (!file.toString().contains(".sppmap")) files.put(output.relativize(file).toString(), Files.readString(file));
        }
        return files;
    }

    private static List<String> differing(Map<String, String> a, Map<String, String> b) {
        var names = new ArrayList<String>();
        assertEquals(a.keySet(), b.keySet());
        for (var name : a.keySet()) if (!a.get(name).equals(b.get(name))) names.add(name);
        return names;
    }

    @Test public void keyOffGeneratesTheSameOutputAndKeyOnChangesOneTableAndTheCatalog() throws Exception {
        var off = generate("");
        assertEquals("generation is deterministic without the key", List.of(), differing(off, generate("")));
        assertTrue(off.values().stream().noneMatch(text -> text.contains("readCached") || text.contains("readCache")));
        var on = generate("readCache: invocation;");
        var changed = differing(off, on);
        assertEquals(changed.toString(), 2, changed.size());
        assertTrue(changed.toString(), changed.stream().anyMatch(name -> name.endsWith("ProductTable.java")));
        assertTrue(changed.toString(), changed.stream().anyMatch(name -> name.endsWith(".properties")));
        var table = on.entrySet().stream().filter(e -> e.getKey().endsWith("ProductTable.java")).findFirst().orElseThrow().getValue();
        assertTrue(table.contains("public boolean readCached() { return true; }"));
        assertFalse(on.entrySet().stream().filter(e -> e.getKey().endsWith("ShelfTable.java")).findFirst().orElseThrow().getValue().contains("readCached"));
    }

    @Test public void sharedCacheKeyEmitsTheProviderOfThatTableOnly() throws Exception {
        var off = generate("");
        for (var provider : List.of("caffeine", "valkey")) {
            var on = generate("readCache: " + provider + ";");
            var changed = differing(off, on);
            assertEquals(changed.toString(), 4, changed.size());
            assertTrue("the project depends on the adapter module", on.get("pom.xml").contains("<artifactId>appframe-cache</artifactId>"));
            assertFalse(off.get("pom.xml").contains("appframe-cache"));
            var table = on.entrySet().stream().filter(e -> e.getKey().endsWith("ProductTable.java")).findFirst().orElseThrow().getValue();
            assertTrue(table.contains("public String sharedReadCache() { return \"" + provider + "\"; }"));
            assertFalse("a shared cache is not the invocation cache", table.contains("readCached"));
            assertTrue(on.entrySet().stream().filter(e -> e.getKey().endsWith(".properties")).anyMatch(e -> e.getValue().contains("readCache=" + provider)));
            assertFalse(on.entrySet().stream().filter(e -> e.getKey().endsWith("ShelfTable.java")).findFirst().orElseThrow().getValue().contains("ReadCache"));
        }
    }

    @Test public void keyIsRefusedOnSnapshotConcurrencyAndUnknownModes() {
        assertThrows(Throwable.class, () -> generate("concurrency: snapshot; readCache: caffeine;"));
        assertThrows(Throwable.class, () -> generate("readCache: memcached;"));
        assertThrows(Throwable.class, () -> generate("concurrency: snapshot; readCache: invocation;"));
        assertThrows(Throwable.class, () -> generate("readCache: forever;"));
        assertThrows(Throwable.class, () -> generate("readCache: invocation; readCache: invocation;"));
    }

    @Test public void agreedBindsOnlyTheNamedCaffeineTable() throws Exception {
        var caffeine = generate("readCache: caffeine;");
        assertTrue(differing(caffeine, generate("readCache: caffeine; consistency: eventual;")).isEmpty());
        var keys = "consistency: agreed; readCache: caffeine;";
        if (!Boolean.getBoolean("spp.test.agreed")) {
            var error = assertThrows(CompilationException.class, () -> generate(keys));
            assertEquals("PERSISTENCE_SHARED_CACHE_PROVIDER_MISSING", error.code());
            assertTrue(error.getMessage(), error.getMessage().contains(
                    "APP key consistency: agreed needs the appframe-cache-agreed module on the classpath"));
            return;
        }
        var agreed = generate(keys);
        assertEquals(2, differing(caffeine, agreed).size());
        assertTrue(agreed.entrySet().stream().anyMatch(e -> e.getKey().endsWith("ProductTable.java")
                && e.getValue().contains("public String sharedReadCache() { return \"agreed\"; }")));
        assertTrue(agreed.entrySet().stream().anyMatch(e -> e.getKey().endsWith(".properties")
                && e.getValue().contains("readCache=caffeine") && e.getValue().contains("consistency=agreed")));
    }

    @Test public void agreedRequiresVersionedCaffeineAndRejectsUnknownOrDuplicateSettings() {
        for (var keys : List.of("consistency: agreed;", "readCache: valkey; consistency: agreed;",
                "readCache: invocation; consistency: agreed;", "readCache: caffeine; consistency: strong;",
                "readCache: caffeine; consistency: agreed; concurrency: snapshot;",
                "readCache: caffeine; consistency: eventual; consistency: agreed;"))
            assertThrows(keys, Throwable.class, () -> generate(keys));
    }

    private Path tallySource(boolean cached) throws Exception {
        Path source = temporary.newFolder().toPath();
        var fixtures = Path.of("src/test/resources/concurrent-settle");
        Files.copy(fixtures.resolve("tally.spp"), source.resolve("tally.spp"));
        String app = Files.readString(fixtures.resolve("tally.app"));
        if (cached) app = app.replace("table COUNTER(Counter) { primarykey", "table COUNTER(Counter) { readCache: caffeine; primarykey");
        Files.writeString(source.resolve("tally.app"), app);
        Files.writeString(source.resolve("tally.phy"), """
                domain tally;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:tally"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend tallyDb { adapter localJdbc; at tallyResource; repository records;
                        config datasourceUrl = "jdbc:h2:mem:tally"; config driverClassName = "org.h2.Driver"; }
                } }
                """);
        return source;
    }

    @Test public void nativeMarksOnlyUnlockedRepositoryQueriesOfTheCaffeineTable() throws Exception {
        var source = tallySource(true);
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", source.toString(), "--environment", "testing",
                "--output", output.toString()});
        String queries = generatedFile(output, "Queries.java");
        for (String name : List.of("findFlagged", "findOpen", "findOpenLocked", "readEvent")) {
            String query = queries.substring(queries.indexOf("/** " + name + ","));
            query = query.substring(0, query.indexOf(");") + 2);
            assertEquals(query, name.equals("findFlagged") || name.equals("findOpen"), query.endsWith(", true);"));
        }
    }

    private Path quantumSource(String wallet, String sink) throws Exception {
        var fixtures = Path.of("src/test/resources/bounded-draw");
        var source = temporary.newFolder().toPath();
        Files.copy(fixtures.resolve("purse.spp"), source.resolve("purse.spp"));
        Files.writeString(source.resolve("purse.app"), Files.readString(fixtures.resolve("purse.app"))
                .replace("table WALLET(Wallet) {", "table WALLET(Wallet) { " + wallet)
                .replace("table SINK(Sink) {", "table SINK(Sink) { " + sink));
        Files.writeString(source.resolve("purse.phy"), """
                domain purse;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:purse"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend purseDb { adapter localJdbc; at purseResource; repository records; quantumStore q;
                        config datasourceUrl = "jdbc:h2:mem:purse"; config driverClassName = "org.h2.Driver"; }
                    quantumStore q { adapter jdbcQuantum; config datasourceUrl = "jdbc:h2:mem:purse"; config driverClassName = "org.h2.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore"; config journalTable = "journal"; config valueTable = "vals"; }
                } }
                """);
        return source;
    }

    @Test public void nativeBindsEachCacheModeForAQuantumTable() throws Exception {
        for (var mode : List.of("invocation", "caffeine", "valkey")) {
            var source = quantumSource("readCache: " + mode + ";", "");
            var output = temporary.newFolder().toPath().resolve("out");
            Main.run(new String[]{"generate", "--source", source.toString(), "--environment", "testing",
                    "--output", output.toString()});
            String wallet = generatedFile(output, "WalletTable.java");
            assertTrue(wallet, mode.equals("invocation") ? wallet.contains("readCached() { return true; }")
                    : wallet.contains("sharedReadCache() { return \"" + mode + "\"; }"));
        }
    }

    @Test public void springCachesOrdinaryImagesOfQuantumRows() throws Exception {
        var source = quantumSource("readCache: invocation;", "readCache: caffeine;");
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        assertTrue(generatedFile(output, "WalletReadCacheInterception.java").contains("SppInvocationReadCache.read("));
        assertTrue(generatedFile(output, "SinkReadCacheInterception.java").contains("SppQuantumReadCache.read("));
        assertFalse(generatedFile(output, "WalletMapper.java").contains("ReadCache."));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/purse/QuantumReadCacheSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/QuantumReadCacheSpringTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }

    /**
     * Audit gate P20 (A-370, A-576): the version column never constrains a quantum column. Every generated UPDATE that moves
     * or merges a quantum column is guarded by the row key (and the quantum bounds) only; the retry cap is the APP key
     * {@code @optimisticRetry} (default 3, see ConcurrentSettleSpringTargetTest).
     */
    @Test public void quantumColumnUpdatesCarryNoVersionCondition() throws Exception {
        var source = quantumSource("readCache: invocation;", "readCache: caffeine;");
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        int checked = 0;
        for (String mapper : List.of("WalletMapper.xml", "SinkMapper.xml")) {
            String xml = generatedFile(output, mapper);
            var update = java.util.regex.Pattern.compile("<update id=\"([^\"]+)\"[^>]*>(.*?)</update>", java.util.regex.Pattern.DOTALL).matcher(xml);
            while (update.find()) {
                String statement = update.group(2);
                boolean quantum = statement.contains("#{amount}") || statement.contains("#{changes.");
                if (!quantum) continue;
                checked++;
                String where = statement.contains("WHERE") ? statement.substring(statement.indexOf("WHERE")) : "";
                assertFalse(mapper + " " + update.group(1) + ": " + statement, where.toUpperCase().contains("SPP_REVISION")
                        || where.toLowerCase().contains("version"));
            }
        }
        assertTrue("no quantum update statement found", checked > 0);
    }

    private static String generatedFile(Path output, String suffix) throws Exception {
        try (var walk = Files.walk(output)) {
            return Files.readString(walk.filter(path -> path.getFileName().toString().endsWith(suffix))
                    .findFirst().orElseThrow());
        }
    }

    private Map<String, String> springProject(boolean cached) throws Exception {
        var source = tallySource(cached);
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        var files = new TreeMap<String, String>();
        try (var walk = Files.walk(output)) {
            for (Path file : walk.filter(Files::isRegularFile).toList())
                files.put(output.relativize(file).toString(), Files.readString(file));
        }
        return files;
    }

    @Test public void springCachesAnAbsentRowOfACaffeineTable() throws Exception {
        var source = tallySource(true);
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/tally/ReadCacheAbsentRowSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/ReadCacheAbsentRowSpringTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }

    @Test public void springHitsAreSharedAndCommitsEvictTheWrittenKeys() throws Exception {
        var on = springProject(true);
        var counter = on.entrySet().stream().filter(e -> e.getKey().endsWith("CounterReadCacheInterception.java")).findFirst().orElseThrow().getValue();
        assertTrue(counter, counter.contains("SppReadCache.written(\"\\\"COUNTER\\\"\", SppTxRows.key(id))"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var source = tallySource(true);
            var output = temporary.newFolder().toPath().resolve("out");
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                    "--environment", "testing", "--out", output.toString()});
            var test = output.resolve("src/test/java/com/servpp/generated/tally/ReadCacheKeyEvictionSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/ReadCacheKeyEvictionSpringTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }

    /**
     * A-594: readCache is a technical service intercepting the query atomic services of the table (entry: key lookup,
     * a hit returns without running the query; exit: store the result) and the write services at exit (evict the
     * written keys); mappers keep SQL and the transaction row registry only, no cache code.
     */
    @Test public void springReadCacheIsAnInterceptionOfTheQueryAndWriteServices() throws Exception {
        var on = springProject(true);
        for (var file : on.entrySet())
            if (file.getKey().endsWith("Mapper.java"))
                assertFalse(file.getKey(), file.getValue().matches("(?s).*Spp(Quantum|Invocation)?ReadCache\\..*"));
        var interception = on.entrySet().stream().filter(e -> e.getKey().endsWith("CounterReadCacheInterception.java"))
                .findFirst().orElseThrow().getValue();
        assertTrue(interception, interception.contains("SppReadCache.read(") && interception.contains("SppReadCache.readList(")
                && interception.contains("SppReadCache.written(") && !interception.contains("org.apache.ibatis"));
        assertTrue(on.values().stream().anyMatch(text -> !text.contains("class CounterReadCacheInterception")
                && text.contains("CounterReadCacheInterception.")));
        assertTrue(on.values().stream().anyMatch(text -> text.contains("CounterReadCacheInterception.written(")));
        assertTrue(on.keySet().stream().noneMatch(name -> name.endsWith("EventReadCacheInterception.java")));
        var off = springProject(false);
        assertTrue(off.keySet().stream().noneMatch(name -> name.endsWith("ReadCacheInterception.java")));
    }

    /** A-594 (a): SppMembers' member-row insert and delete are write exits of the member table's read-cache interception. */
    @Test public void springMemberWritesEvictTheCachedKey() throws Exception {
        var from = Path.of("src/test/resources/ngr-gaps/members");
        var source = temporary.newFolder().toPath();
        for (String name : new String[]{"book.spp", "book.phy", "book.spptest"}) Files.copy(from.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("book.app"), Files.readString(from.resolve("book.app"))
                + "tables roles {\n    table SPP_HOLD(Hold) { readCache: caffeine; primarykey(Hold.eventNo); }\n}\n");
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        String store = generatedFile(output, "AccountStore.java").replaceAll("\\s+", " ");
        assertTrue(store, store.contains(".insert(m); HoldReadCacheInterception.written(")
                && store.contains(".delete(m.getEventNo()); HoldReadCacheInterception.written("));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/book/MemberReadCacheSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/MemberReadCacheSpringTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }

    @Test public void springServesReadsOfACaffeineTableFromTheSharedCache() throws Exception {
        var off = springProject(false);
        assertTrue(off.keySet().stream().noneMatch(name -> name.endsWith("SppReadCache.java")));
        assertFalse(off.get("pom.xml").contains("caffeine"));
        assertTrue(off.values().stream().noneMatch(text -> text.contains("SppReadCache")));
        assertTrue("no readCache table: no audit", off.keySet().stream().noneMatch(name -> name.endsWith("SppCacheAudit.java"))
                && off.values().stream().noneMatch(text -> text.contains("SppCacheAudit")));
        var on = springProject(true);
        assertTrue("readCache: the cache-vs-database audit is a test-scope helper",
                on.keySet().stream().anyMatch(name -> name.startsWith("src/test/") && name.endsWith("SppCacheAudit.java"))
                && on.keySet().stream().noneMatch(name -> name.startsWith("src/main/") && name.endsWith("SppCacheAudit.java")));
        assertTrue(on.keySet().stream().anyMatch(name -> name.endsWith("SppReadCache.java")));
        assertTrue(on.get("pom.xml").contains("<artifactId>caffeine</artifactId>"));
        var counter = on.entrySet().stream().filter(e -> e.getKey().endsWith("CounterReadCacheInterception.java")).findFirst().orElseThrow().getValue();
        assertTrue(counter.contains("SppReadCache.read(") && counter.contains("SppReadCache.written("));
        assertTrue("queries of the table by other keys are served too", counter.contains("SppReadCache.readList("));
        var event = on.entrySet().stream().filter(e -> e.getKey().endsWith("EventMapper.java")).findFirst().orElseThrow().getValue();
        assertFalse(event.contains("SppReadCache"));
    }

    /** Gate G1 (A-607): a fixture with a caffeine table and a .spptest that reads it, built with --tests so generated test classes exist. */
    @Test public void generatedTestClassesRunTheCacheAuditAndTheAuditCatchesAStaleEntry() throws Exception {
        var source = Path.of("src/test/resources/cache-audit").toAbsolutePath();
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", output.toString()});
        var generated = new ArrayList<String>();
        try (var walk = Files.walk(output.resolve("src/test/java"))) {
            for (Path file : walk.filter(f -> f.getFileName().toString().endsWith("Test.java")).toList())
                if (Files.readString(file).contains("@SpringBootTest")) generated.add(Files.readString(file));
        }
        assertFalse("the fixture generates test classes (a vacuous allMatch proves nothing)", generated.isEmpty());
        assertTrue("every generated test class runs the audit", generated.stream().allMatch(text -> text.contains("SppCacheAudit.class")));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/tally/CacheAuditProofSpringTest.java");
            Files.copy(Path.of("src/test/resources/spring-mybatis/CacheAuditProofSpringTest.java"), test);
            SpringTargetTest.verify(output);
            String log = Files.readString(output.resolve("verify.log"));
            var line = java.util.regex.Pattern.compile("CACHE-AUDIT entries=(\\d+) problems=(\\d+)").matcher(log);
            assertTrue("the gate report records the audit line", line.find());
            assertTrue("the audit saw cache entries (not idle)", Long.parseLong(line.group(1)) > 0);
            assertEquals("no stale entry in the generated tests", "0", line.group(2));
            assertTrue("the generated spptest class ran", log.contains("CacheAuditProofSpringTest") && log.contains("TallyAKeyedSettlement"));
        }
    }
}
