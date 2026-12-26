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

/** The pick expression on a generated H2 deployment: the GCM00053-shaped slip transfer, match counts, first/last, calculate. */
public class PickRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:pick_runtime;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain d;
            Entity Slot short slot { String owner; String kind; int rank; quantum decimal pieces; }
            Role Giving short giving, givings;
            Role Receiving short receiving, receivings;
            take Slot as Giving;
            take Slot as Receiving;
            Role Row short row, rows { String kind; decimal units; }
            Contract Slip short slip { String giver; String taker; decimal total; Row[] rows; }
            atomic query findGivings(Giving[]);
            atomic query findReceivings(Receiving[]);
            atomic query findSlots(Slot[]);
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
            // Keys only the first line of the slip: later lines have no position to pick.
            atomic calculate keyFirstLine(Slip, Giving[], Receiving[]) {
                givings = new Giving[] {};
                receivings = new Receiving[] {};
                boolean done = false;
                for (Row line : slip.rows) {
                    if (!done) {
                        Giving source = new Giving();
                        source.owner = slip.giver;
                        source.kind = line.kind;
                        givings += source;
                        Receiving target = new Receiving();
                        target.owner = slip.taker;
                        target.kind = line.kind;
                        receivings += target;
                        done = true;
                    }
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
            atomic calculate keyFirstSlot(Slip, Slot[]) {
                slots = new Slot[] {};
                boolean done = false;
                for (Row line : slip.rows) {
                    if (!done) {
                        Slot source = new Slot();
                        source.owner = slip.giver;
                        source.kind = line.kind;
                        slots += source;
                        Slot target = new Slot();
                        target.owner = slip.taker;
                        target.kind = line.kind;
                        slots += target;
                        done = true;
                    }
                }
            }
            quantum update moveSlip(Slip, Giving[], Receiving[]) {
                for (Row line : slip.rows) {
                    Giving source = givings[owner == slip.giver && kind == line.kind].one;
                    Receiving target = receivings[owner == slip.taker && kind == line.kind].one;
                    source.pieces -> target.pieces : line.units;
                }
            }
            // The amount reads the rank of the element a key that is too short may match twice.
            quantum update moveByRank(Slip, Slot[]) {
                for (Row line : slip.rows) {
                    Slot source = slots[owner == slip.giver && kind == line.kind].one;
                    Slot target = slots[owner == slip.taker && kind == line.kind].one;
                    Slot ranked = slots[kind == line.kind].one;
                    source.pieces -> target.pieces : line.units * ranked.rank;
                }
            }
            quantum update moveByFirstRank(Slip, Slot[]) {
                for (Row line : slip.rows) {
                    Slot source = slots[owner == slip.giver && kind == line.kind].one;
                    Slot target = slots[owner == slip.taker && kind == line.kind].one;
                    Slot ranked = slots[kind == line.kind].first;
                    source.pieces -> target.pieces : line.units * ranked.rank;
                }
            }
            quantum update moveByLastRank(Slip, Slot[]) {
                for (Row line : slip.rows) {
                    Slot source = slots[owner == slip.giver && kind == line.kind].one;
                    Slot target = slots[owner == slip.taker && kind == line.kind].one;
                    Slot ranked = slots[kind == line.kind].last;
                    source.pieces -> target.pieces : line.units * ranked.rank;
                }
            }
            // The picks of a calculate decide slip.total; the transfer that follows moves it, so the journal shows the result.
            quantum update moveTotal(Slip, Slot[]) {
                for (Row line : slip.rows) {
                    Slot source = slots[owner == slip.giver && kind == line.kind].one;
                    Slot target = slots[owner == slip.taker && kind == line.kind].one;
                    source.pieces -> target.pieces : slip.total;
                }
            }
            atomic calculate tally(Slip, Slot[]) {
                slip.total = 0;
                for (Row line : slip.rows) {
                    Slot held = slots[owner == slip.giver && kind == line.kind].one;
                    slip.total += held.rank * line.units;
                }
            }
            atomic calculate tallyAny(Slip, Slot[]) {
                slip.total = 0;
                for (Row line : slip.rows) {
                    Slot held = slots[kind == line.kind].one;
                    slip.total += held.rank * line.units;
                }
            }
            atomic calculate tallyFirst(Slip, Slot[]) {
                slip.total = 0;
                for (Row line : slip.rows) {
                    Slot held = slots[kind == line.kind].first;
                    slip.total += held.rank * line.units;
                }
            }
            atomic calculate tallyLast(Slip, Slot[]) {
                slip.total = 0;
                for (Row line : slip.rows) {
                    Slot held = slots[kind == line.kind].last;
                    slip.total += held.rank * line.units;
                }
            }
            Scenario transfer(Slip, Giving[], Receiving[]) {
                keySlip(slip, givings, receivings);
                transaction {
                    findGivings(givings);
                    findReceivings(receivings);
                    moveSlip(slip, givings, receivings) bounds { givings.pieces: [null, null]; };
                }
            }
            Scenario transferStrict(Slip, Giving[], Receiving[]) {
                keySlip(slip, givings, receivings);
                transaction {
                    findGivings(givings);
                    findReceivings(receivings);
                    moveSlip(slip, givings, receivings) bounds { givings.pieces: [0, null]; };
                }
            }
            Scenario transferShort(Slip, Giving[], Receiving[]) {
                keyFirstLine(slip, givings, receivings);
                transaction {
                    findGivings(givings);
                    findReceivings(receivings);
                    moveSlip(slip, givings, receivings) bounds { givings.pieces: [null, null]; };
                }
            }
            Scenario rankDefault(Slip, Slot[]) {
                keySlots(slip, slots);
                transaction {
                    findSlots(slots);
                    moveByRank(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario rankFirst(Slip, Slot[]) {
                keySlots(slip, slots);
                transaction {
                    findSlots(slots);
                    moveByFirstRank(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario rankLast(Slip, Slot[]) {
                keySlots(slip, slots);
                transaction {
                    findSlots(slots);
                    moveByLastRank(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario total(Slip, Slot[]) {
                keySlots(slip, slots);
                findSlots(slots);
                tally(slip, slots);
                transaction {
                    moveTotal(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario totalShort(Slip, Slot[]) {
                keyFirstSlot(slip, slots);
                findSlots(slots);
                tally(slip, slots);
                transaction {
                    moveTotal(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario totalAny(Slip, Slot[]) {
                keySlots(slip, slots);
                findSlots(slots);
                tallyAny(slip, slots);
                transaction {
                    moveTotal(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario totalFirst(Slip, Slot[]) {
                keySlots(slip, slots);
                findSlots(slots);
                tallyFirst(slip, slots);
                transaction {
                    moveTotal(slip, slots) bounds { slots.pieces: [null, null]; };
                }
            }
            Scenario totalLast(Slip, Slot[]) {
                keySlots(slip, slots);
                findSlots(slots);
                tallyLast(slip, slots);
                transaction {
                    moveTotal(slip, slots) bounds { slots.pieces: [null, null]; };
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
                    quantum resource(movement, Slot.pieces) moveTotal;
                    quantum resource(movement, Slot.pieces) moveByRank;
                    quantum resource(movement, Slot.pieces) moveByFirstRank;
                    quantum resource(movement, Slot.pieces) moveByLastRank;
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
        GeneratedDatabaseFixture.run(root, source, "d", Fixture.class, variant);
    }

    @Test public void theSlipTransferWrittenWithPickMovesEveryLine() throws Exception { run("loop"); }
    @Test public void aLineWithoutAPositionRollsTheWholeSlipBack() throws Exception { run("missing"); }
    @Test public void aKeyThatMatchesTwoPositionsRollsBack() throws Exception { run("ambiguous"); }
    @Test public void pickFirstAndPickLastResolveSeveralMatches() throws Exception { run("firstlast"); }
    @Test public void aLegBelowItsBoundStillRollsBackEveryLeg() throws Exception { run("bound"); }
    @Test public void pickInCalculateReturnsTheElementAndRollsBackOnZeroOrManyMatches() throws Exception { run("calculate"); }
    @Test public void oppositePickTransfersNeverDeadlockAndConserve() throws Exception { run("concurrent"); }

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
            int[] rank = {1};
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> {
                try {
                    // Ranks: A|X 1, A|Y 2, B|X 3, B|Y 4.
                    for (String owner : new String[]{"A", "B"}) for (String kind : new String[]{"X", "Y"}) {
                        var row = slot.getDeclaredConstructor().newInstance();
                        slot.getMethod("setOwner", String.class).invoke(row, owner);
                        slot.getMethod("setKind", String.class).invoke(row, kind);
                        for (var method : slot.getMethods())
                            if (method.getName().equals("setRank")) method.invoke(row, rank[0]);
                        rank[0]++;
                        repository.insert("Slot", id(owner, kind), row);
                        GeneratedDatabaseFixture.firstRow();
                    }
                } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
            }));
            boolean concurrent = args[0].equals("concurrent");
            store.seedCurrentValue("$state", "Slot.pieces", id("A", "X"), BigDecimal.valueOf(concurrent ? 100 : 10));
            store.seedCurrentValue("$state", "Slot.pieces", id("A", "Y"), BigDecimal.valueOf(concurrent ? 100 : 5));
            store.seedCurrentValue("$state", "Slot.pieces", id("B", "X"), BigDecimal.valueOf(concurrent ? 100 : 0));
            store.seedCurrentValue("$state", "Slot.pieces", id("B", "Y"), BigDecimal.valueOf(concurrent ? 100 : 0));
            var observer = new JdbcQuantumJournalStore(dataSource, "d_journal", "d_value");
            switch (args[0]) {
                case "loop" -> {
                    call(runtime, mapper, "transfer", rows("X", 4, "Y", 5));
                    expect(observer, 6, 0, 4, 5);
                    assertEquals(4, observer.findAll().size());
                }
                case "missing" -> {
                    // Only the first line is keyed: the second line's pick finds no position and nothing is booked.
                    rejects("QUANTUM_MATCH_MISSING", () -> call(runtime, mapper, "transferShort", rows("X", 4, "Y", 5)));
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                    call(runtime, mapper, "transferShort", rows("X", 4));
                    expect(observer, 6, 5, 4, 0);
                }
                case "ambiguous" -> {
                    // pick by kind alone matches A|X and B|X.
                    rejects("QUANTUM_MATCH_AMBIGUOUS", () -> call(runtime, mapper, "rankDefault", rows("X", 1), "slots"));
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                }
                case "firstlast" -> {
                    call(runtime, mapper, "rankFirst", rows("X", 1), "slots");      // first match A|X: rank 1
                    expect(observer, 9, 5, 1, 0);
                    call(runtime, mapper, "rankLast", rows("X", 1), "slots");       // last match B|X: rank 3
                    expect(observer, 6, 5, 4, 0);
                }
                case "bound" -> {
                    // The scenario answers a business rejection with an empty response; the state shows the rollback.
                    try { call(runtime, mapper, "transferStrict", rows("X", 4, "Y", 8)); }
                    catch (RuntimeException rejected) { assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_BOUND")); }
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                    call(runtime, mapper, "transferStrict", rows("X", 4, "Y", 5));
                    expect(observer, 6, 0, 4, 5);
                }
                case "calculate" -> {
                    call(runtime, mapper, "total", rows("X", 2), "slots");            // held A|X rank 1: total 2
                    expect(observer, 8, 5, 2, 0);
                    rejects("PICK_MATCH_AMBIGUOUS", () -> call(runtime, mapper, "totalAny", rows("X", 1), "slots"));
                    expect(observer, 8, 5, 2, 0);
                    rejects("PICK_MATCH_MISSING", () -> call(runtime, mapper, "totalShort", rows("X", 1, "Y", 1), "slots"));
                    expect(observer, 8, 5, 2, 0);
                    call(runtime, mapper, "totalFirst", rows("X", 2), "slots");       // first of A|X, B|X: rank 1, total 2
                    expect(observer, 6, 5, 4, 0);
                    call(runtime, mapper, "totalLast", rows("X", 2), "slots");        // last: B|X rank 3, total 6
                    expect(observer, 0, 5, 10, 0);
                    assertEquals(6, observer.findAll().size());
                }
                case "concurrent" -> {
                    // Opposite slips lock every position, picked or not, in one sorted order.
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

        interface Action { void run() throws Exception; }

        private static void rejects(String code, Action action) throws Exception {
            try { action.run(); }
            catch (RuntimeException rejected) {
                assertTrue(rejected.toString(), rejected.toString().contains(code));
                return;
            }
            fail("expected " + code);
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

        private static Object call(GeneratedApp runtime, ObjectMapper mapper, String service,
                                   List<Map<String, Object>> rows, String... collections) throws Exception {
            return call(runtime, mapper, service, "A", "B", rows, collections);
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
