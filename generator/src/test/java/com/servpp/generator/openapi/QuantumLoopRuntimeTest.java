package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.TransactionMode;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Basic package E: quantum transfers in a for-each between two role collections (or two members) of one player. */
public class QuantumLoopRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:quantum_loop_runtime;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain d;
            Entity Slot short slot { String owner; String kind; quantum decimal pieces; }
            Role Giving short giving, givings;
            Role Receiving short receiving, receivings;
            take Slot as Giving;
            take Slot as Receiving;
            Role Row short row, rows { String kind; decimal units; boolean skip; boolean reverse; }
            Contract Slip short slip { String giver; String taker; Row[] rows; }
            atomic query findGivings(Giving[]);
            atomic query findReceivings(Receiving[]);
            atomic query findSlots(Slot[]);
            // One key per kind on the slip: a position is one object however many lines move it.
            atomic calculate keySlip(Slip, Giving[], Receiving[]) {
                givings = new Giving[] {};
                receivings = new Receiving[] {};
                for (Row line : slip.rows) {
                    boolean listed = false;
                    for (Giving known : givings) {
                        if (known.kind == line.kind) { listed = true; }
                    }
                    if (!listed) {
                        Giving source = new Giving();
                        source.owner = slip.giver;
                        source.kind = line.kind;
                        givings += source;
                        Receiving target = new Receiving();
                        target.owner = slip.taker;
                        target.kind = line.kind;
                        receivings += target;
                    }
                }
            }
            // One key per line, so a repeated kind keys the same position twice.
            atomic calculate keySlipAll(Slip, Giving[], Receiving[]) {
                givings = new Giving[] {};
                receivings = new Receiving[] {};
                for (Row line : slip.rows) {
                    Giving source = new Giving();
                    source.owner = slip.giver;
                    source.kind = line.kind;
                    givings += source;
                    Receiving target = new Receiving();
                    target.owner = slip.taker;
                    target.kind = line.kind;
                    receivings += target;
                }
            }
            atomic calculate keySlots(Slip, Slot[]) {
                slots = new Slot[] {};
                for (Row line : slip.rows) {
                    boolean listed = false;
                    for (Slot known : slots) {
                        if (known.kind == line.kind) { listed = true; }
                    }
                    if (!listed) {
                        Slot source = new Slot();
                        source.owner = slip.giver;
                        source.kind = line.kind;
                        slots += source;
                        Slot target = new Slot();
                        target.owner = slip.taker;
                        target.kind = line.kind;
                        slots += target;
                    }
                }
            }
            quantum update moveSlip(Slip, Giving[], Receiving[]) {
                for (Row line : slip.rows) {
                    for (Giving source : givings) {
                        for (Receiving target : receivings) {
                            if (line.skip == false && source.kind == line.kind && target.kind == line.kind) {
                                source.pieces -> target.pieces : line.units;
                            }
                        }
                    }
                }
            }
            quantum update moveWithin(Slip, Slot[]) {
                for (Row line : slip.rows) {
                    for (Slot source : slots) {
                        for (Slot target : slots) {
                            if (source.owner == slip.giver && target.owner == slip.taker
                                    && source.kind == line.kind && target.kind == line.kind) {
                                source.pieces -> target.pieces : line.units;
                            }
                        }
                    }
                }
            }
            quantum update moveBoth(Slip, Slot[]) {
                for (Row line : slip.rows) {
                    for (Slot source : slots) {
                        for (Slot target : slots) {
                            if (source.kind == line.kind && target.kind == line.kind) {
                                if (line.reverse && source.owner == slip.taker && target.owner == slip.giver) {
                                    source.pieces -> target.pieces : line.units;
                                }
                                if (!line.reverse && source.owner == slip.giver && target.owner == slip.taker) {
                                    source.pieces -> target.pieces : line.units;
                                }
                            }
                        }
                    }
                }
            }
            Scenario transfer(Slip, Giving[], Receiving[]) {
                transaction {
                    keySlip(slip, givings, receivings);
                    findGivings(givings);
                    findReceivings(receivings);
                    moveSlip(slip, givings, receivings) bounds { givings.pieces: [null, null]; };
                }
            }
            Scenario transferStrict(Slip, Giving[], Receiving[]) {
                transaction {
                    keySlip(slip, givings, receivings);
                    findGivings(givings);
                    findReceivings(receivings);
                    moveSlip(slip, givings, receivings) bounds { givings.pieces: [0, null]; };
                }
            }
            Scenario transferDuplicate(Slip, Giving[], Receiving[]) {
                transaction {
                    keySlipAll(slip, givings, receivings);
                    findGivings(givings);
                    findReceivings(receivings);
                    moveSlip(slip, givings, receivings) bounds { givings.pieces: [null, null]; };
                }
            }
            Scenario overdrawAndRepay(Slip, Slot[]) {
                transaction {
                    keySlots(slip, slots);
                    findSlots(slots);
                    moveBoth(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario overdrawAndRepayBounded(Slip, Slot[]) {
                transaction {
                    keySlots(slip, slots);
                    findSlots(slots);
                    moveBoth(slip, slots) bounds { slots.pieces: [0, null]; };
                }
            }
            Scenario shuffle(Slip, Slot[]) {
                transaction {
                    keySlots(slip, slots);
                    findSlots(slots);
                    moveWithin(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            """;

    private void run(String variant) throws Exception {
        var root = temporary.newFolder().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("d.spp"), SPP);
        Files.writeString(source.resolve("d.app"), """
                domain d;
                application dApp { deploy d; }
                transactions { default at resource records; }
                tables entities { table SLOTS(Slot) { primarykey(Slot.owner, Slot.kind); } }
                quantumStore values { attribute Slot.pieces; }
                scope { local {
                    repository(Slot) using records findGivings;
                    repository(Slot) using records findReceivings;
                    repository(Slot) using records findSlots;
                    quantum resource(movement, Slot.pieces) moveSlip;
                    quantum resource(movement, Slot.pieces) moveWithin;
                    quantum resource(movement, Slot.pieces) moveBoth;
                } }
                """);
        Files.writeString(source.resolve("d.phy"), """
                domain d;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config persistenceMode = LOCAL; config persistenceResource = records;
                        config datasourceUrl = "%1$s";
                        config driverClassName = "org.h2.Driver";
                    }
                    backend database {
                        adapter localJdbc;
                        quantum movement;
                        repository records;
                        quantumStore values;
                        config datasourceUrl = "%1$s";
                        config driverClassName = "org.h2.Driver";
                    }
                    quantumStore values {
                        adapter jdbcQuantum;
                        config datasourceUrl = "%1$s";
                        config driverClassName = "org.h2.Driver";
                        config journalTable = "d_journal";
                        config valueTable = "d_value";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                    }
                }
                """.formatted(JDBC));
        if (System.getProperty("e.gen") != null) com.servpp.generator.GeneratorUtil.execute(source.toFile(), java.nio.file.Path.of(System.getProperty("e.gen"), "yaml").toFile(), java.nio.file.Path.of(System.getProperty("e.gen"), "java").toFile(), "generated");
        GeneratedDatabaseFixture.run(root, source, "d", Fixture.class, variant);
    }

    @Test public void roleCollectionsOfOnePlayerTransferInALoop() throws Exception { run("loop"); }
    @Test public void aRepeatedKindMovesTheSamePositionsTwice() throws Exception { run("repeated"); }
    @Test public void aLegBelowItsBoundRollsBackEveryLeg() throws Exception { run("bound"); }
    @Test public void aLegThatOverdrawsIsRepaidByALaterLegWhenTheNetResultHolds() throws Exception { run("repay"); }
    @Test public void aPositionKeyedTwiceInOneCollectionIsRejected() throws Exception { run("duplicate"); }
    /** Giver and taker are the same owner: A|X is a member of both collections, so the command is rejected. */
    @Test public void aPositionInTwoCollectionsIsRejectedAsDuplicated() throws Exception { run("twoCollections"); }
    @Test public void twoMembersOfOnePlayerCollectionTransferInALoop() throws Exception { run("within"); }
    @Test public void oppositeTransfersLockInOneOrderAndNeverDeadlock() throws Exception { run("concurrent"); }

    @Test public void oppositeTransfersOverTwoPluralFindsNeverDeadlock() throws Exception { run("concurrent2"); }

    public static class Fixture {
        static String id(String owner, String kind) { return com.servpp.service.repository.CompositeObjectId.encode(List.of(owner, kind)); }

        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = GeneratedApp.boot(dataSource, mapper);
            runtime.install("dApp");
            var repository = runtime.repository();
            var slot = Class.forName("generated.d.model.Slot");
            var store = runtime.journal();
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> {
                try {
                    for (String owner : new String[]{"A", "B"}) for (String kind : new String[]{"X", "Y"}) {
                        var row = slot.getDeclaredConstructor().newInstance();
                        slot.getMethod("setOwner", String.class).invoke(row, owner);
                        slot.getMethod("setKind", String.class).invoke(row, kind);
                        repository.insert("Slot", id(owner, kind), row);
                    }
                } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
            }));
            long start = args[0].startsWith("concurrent") ? 100 : 10;
            store.seedCurrentValue("$state", "Slot.pieces", id("A", "X"), BigDecimal.valueOf(start));
            store.seedCurrentValue("$state", "Slot.pieces", id("A", "Y"), BigDecimal.valueOf(args[0].startsWith("concurrent") ? 100 : 5));
            store.seedCurrentValue("$state", "Slot.pieces", id("B", "X"), args[0].startsWith("concurrent") ? BigDecimal.valueOf(100) : BigDecimal.ZERO);
            store.seedCurrentValue("$state", "Slot.pieces", id("B", "Y"), args[0].startsWith("concurrent") ? BigDecimal.valueOf(100) : BigDecimal.ZERO);
            var observer = new JdbcQuantumJournalStore(dataSource, "d_journal", "d_value");
            switch (args[0]) {
                case "loop" -> {
                    call(runtime, mapper, "transfer", "A", "B", rows("X", 4, "Y", 5));
                    expect(observer, 6, 0, 4, 5);
                    assertEquals(4, observer.findAll().size());
                }
                case "repeated" -> {
                    call(runtime, mapper, "transfer", "A", "B", rows("X", 4, "X", 3));
                    expect(observer, 3, 5, 7, 0);
                    assertEquals(2, observer.findAll().size());
                }
                case "bound" -> {
                    // The scenario answers a business rejection with an empty response; the state shows the rollback.
                    try { call(runtime, mapper, "transferStrict", "A", "B", rows("X", 4, "Y", 8)); }
                    catch (RuntimeException rejected) { assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_BOUND")); }
                    
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                    call(runtime, mapper, "transferStrict", "A", "B", rows("X", 4, "Y", 5));
                    expect(observer, 6, 0, 4, 5);
                }
                case "repay" -> {
                    // Row one takes A|Y to -3 and row two puts 8 back: bounds are checked once on the net result,
                    // so the bounded call succeeds exactly like the unbounded one.
                    var overdraw = rows("Y", 8, "Y", 8);
                    overdraw.set(1, Map.of("kind", "Y", "units", 8, "reverse", true));
                    call(runtime, mapper, "overdrawAndRepay", "A", "B", overdraw, "slots");
                    expect(observer, 10, 5, 0, 0);
                    call(runtime, mapper, "overdrawAndRepayBounded", "A", "B", overdraw, "slots");
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(4, observer.findAll().size());
                    // A net result outside the bound fails the whole command and books nothing.
                    try { call(runtime, mapper, "overdrawAndRepayBounded", "A", "B", rows("Y", 8), "slots"); }
                    catch (RuntimeException rejected) { assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_BOUND")); }
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(4, observer.findAll().size());
                }
                case "duplicate" -> {
                    try { call(runtime, mapper, "transferDuplicate", "A", "B", rows("X", 4, "X", 3)); fail("one position keyed twice"); }
                    catch (RuntimeException rejected) {
                        assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED"));
                    }
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                }
                case "twoCollections" -> {
                    try { call(runtime, mapper, "transfer", "A", "A", rows("X", 4)); fail("one position in two collections"); }
                    catch (RuntimeException rejected) {
                        assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED"));
                    }
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                }
                case "within" -> {
                    call(runtime, mapper, "shuffle", "A", "B", rows("X", 4, "Y", 5), "slots");
                    expect(observer, 6, 0, 4, 5);
                    assertEquals(4, observer.findAll().size());
                }
                case "concurrent" -> {
                    // One plural find hydrates (and locks) the rows of both tellers in key order; two finds would lock in call order.
                    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
                    List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<>();
                    for (String[] direction : new String[][]{{"A", "B"}, {"B", "A"}}) done.add(pool.submit(() -> {
                        for (int i = 0; i < 25; i++) {
                            try { call(runtime, mapper, "shuffle", direction[0], direction[1], rows("X", 1, "Y", 1), "slots"); }
                            catch (Exception failure) { throw new IllegalStateException(failure); }
                        }
                    }));
                    for (var future : done) future.get(60, java.util.concurrent.TimeUnit.SECONDS);
                    pool.shutdown();
                    expect(observer, 100, 100, 100, 100);
                    assertEquals(25 * 2 * 4, observer.findAll().size());
                }
                case "concurrent2" -> {
                    // Two plural finds (givings, then receivings): tellers A->B and B->A would take rows in opposite call order
                    // if hydration locked them; hydration reads take no lock, so only the sorted quantum step locks.
                    var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
                    List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<>();
                    for (String[] direction : new String[][]{{"A", "B"}, {"B", "A"}, {"A", "B"}, {"B", "A"}}) done.add(pool.submit(() -> {
                        for (int i = 0; i < 30; i++) {
                            try { call(runtime, mapper, "transfer", direction[0], direction[1], rows("X", 1, "Y", 1)); }
                            catch (Exception failure) { throw new IllegalStateException(failure); }
                        }
                    }));
                    for (var future : done) future.get(60, java.util.concurrent.TimeUnit.SECONDS);
                    pool.shutdown();
                    expect(observer, 100, 100, 100, 100);
                    assertEquals(30 * 4 * 4, observer.findAll().size());
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
        }

        private static List<Map<String, Object>> rows(Object... pairs) {
            List<Map<String, Object>> rows = new java.util.ArrayList<>();
            for (int i = 0; i < pairs.length; i += 2) rows.add(Map.of("kind", pairs[i], "units", pairs[i + 1]));
            return rows;
        }

        private static void expect(JdbcQuantumJournalStore observer, long ax, long ay, long bx, long by) {
            assertEquals(0, BigDecimal.valueOf(ax).compareTo(observer.findCurrentValue("Slot.pieces", id("A", "X")).orElseThrow()));
            assertEquals(0, BigDecimal.valueOf(ay).compareTo(observer.findCurrentValue("Slot.pieces", id("A", "Y")).orElseThrow()));
            assertEquals(0, BigDecimal.valueOf(bx).compareTo(observer.findCurrentValue("Slot.pieces", id("B", "X")).orElseThrow()));
            assertEquals(0, BigDecimal.valueOf(by).compareTo(observer.findCurrentValue("Slot.pieces", id("B", "Y")).orElseThrow()));
        }

        private static Object call(GeneratedApp runtime, ObjectMapper mapper, String service, String giver, String taker,
                                 List<Map<String, Object>> rows, String... collections) throws Exception {
            var body = new java.util.HashMap<String, Object>();
            body.put("slip", Map.of("giver", giver, "taker", taker, "rows", rows));
            if (collections.length == 0) { body.put("givings", List.of()); body.put("receivings", List.of()); }
            else body.put(collections[0], List.of());
            var request = mapper.convertValue(body, Class.forName("generated.d.model."
                    + Character.toUpperCase(service.charAt(0)) + service.substring(1) + "Request"));
            return runtime.execute("d." + service, request);
        }
    }
}
