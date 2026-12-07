package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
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

/**
 * Collection quantum bounds evaluated per member: {@code slots.pieces: [slots.reserve, null]} gives every member its own
 * minimum, and any member below its own minimum rejects the whole transfer atomically.
 */
public class QuantumMemberBoundRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:quantum_member_bound;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain d;
            Entity Slot short slot { String owner; String kind; int reserve; int ceiling; quantum decimal pieces; }
            Role Row short row, rows { String kind; decimal units; }
            Contract Slip short slip { String giver; String taker; Row[] rows; }
            atomic query findSlots(Slot[]);
            atomic calculate keySlots(Slip, Slot[]) {
                slots = new Slot[] {};
                for (Row line : slip.rows) {
                    Slot source = new Slot();
                    source.owner = slip.giver;
                    source.kind = line.kind;
                    slots = append(slots, source);
                    Slot target = new Slot();
                    target.owner = slip.taker;
                    target.kind = line.kind;
                    slots = append(slots, target);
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
            Scenario serial shuffleReserve(Slip, Slot[]) {
                transaction {
                    keySlots(slip, slots);
                    findSlots(slots);
                    moveWithin(slip, slots) bounds { slots.pieces: [slots.reserve, null]; };
                }
            }
            Scenario serial shuffleBand(Slip, Slot[]) {
                transaction {
                    keySlots(slip, slots);
                    findSlots(slots);
                    moveWithin(slip, slots) bounds { slots.pieces: [slots.reserve, slots.ceiling]; };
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
                    repository(argument(0, Slot.owner), argument(0, Slot.kind), slots) using records findSlots;
                    quantum resource(movement, Slot.pieces) moveWithin;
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

    @Test public void everyMemberKeepsItsOwnMinimum() throws Exception { run("reserve"); }
    @Test public void aMemberBelowItsOwnMinimumRollsBackEveryMember() throws Exception { run("rollback"); }
    @Test public void minimumAndMaximumBothComeFromTheMember() throws Exception { run("band"); }

    public static class Fixture {
        static String id(String owner, String kind) { return com.servpp.service.repository.CompositeObjectId.encode(List.of(owner, kind)); }

        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, mapper, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "dApp");
            var repository = runtime.getRepository();
            var slot = Class.forName("generated.d.model.Slot");
            var store = runtime.getQuantumJournalStore();
            // reserve: A|X 0, A|Y 3, B|X 0, B|Y 0;  ceiling: B|X 6, B|Y 100, A rows 100
            int[][] reserves = {{0, 3}, {0, 0}};
            int[][] ceilings = {{100, 100}, {6, 100}};
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> {
                try {
                    String[] owners = {"A", "B"}, kinds = {"X", "Y"};
                    for (int o = 0; o < 2; o++) for (int k = 0; k < 2; k++) {
                        var row = slot.getDeclaredConstructor().newInstance();
                        slot.getMethod("setOwner", String.class).invoke(row, owners[o]);
                        slot.getMethod("setKind", String.class).invoke(row, kinds[k]);
                        slot.getMethod("setReserve", Integer.class).invoke(row, reserves[o][k]);
                        slot.getMethod("setCeiling", Integer.class).invoke(row, ceilings[o][k]);
                        repository.insert("Slot", id(owners[o], kinds[k]), row);
                    }
                } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
            }));
            store.seedCurrentValue("$state", "Slot.pieces", id("A", "X"), BigDecimal.valueOf(10));
            store.seedCurrentValue("$state", "Slot.pieces", id("A", "Y"), BigDecimal.valueOf(5));
            store.seedCurrentValue("$state", "Slot.pieces", id("B", "X"), BigDecimal.ZERO);
            store.seedCurrentValue("$state", "Slot.pieces", id("B", "Y"), BigDecimal.ZERO);
            var observer = new JdbcQuantumJournalStore(dataSource, "d_journal", "d_value");
            switch (args[0]) {
                case "reserve" -> {
                    // A|X may go to 0 (its reserve), A|Y to 3 (its reserve): X moves 10 and Y moves 2.
                    call(runtime, mapper, "shuffleReserve", rows("X", 10, "Y", 2));
                    expect(observer, 0, 3, 10, 2);
                }
                case "rollback" -> {
                    // Y would leave A|Y at 1, below its own reserve 3: the X leg is rolled back too.
                    // The scenario answers a business rejection with an empty response; the state shows the rollback.
                    try { call(runtime, mapper, "shuffleReserve", rows("X", 4, "Y", 4)); }
                    catch (RuntimeException rejected) { assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_BOUND")); }
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                    // A|X's own reserve is 0, so its leg alone is allowed.
                    call(runtime, mapper, "shuffleReserve", rows("X", 10));
                    expect(observer, 0, 5, 10, 0);
                }
                case "band" -> {
                    // B|X has ceiling 6: receiving 7 breaks the maximum of that member only.
                    try { call(runtime, mapper, "shuffleBand", rows("X", 7, "Y", 1)); }
                    catch (RuntimeException rejected) { assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_BOUND")); }
                    expect(observer, 10, 5, 0, 0);
                    assertEquals(0, observer.findAll().size());
                    call(runtime, mapper, "shuffleBand", rows("X", 6, "Y", 2));
                    expect(observer, 4, 3, 6, 2);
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

        private static Object call(LocalGeneratedServiceRuntime runtime, ObjectMapper mapper, String service,
                                   List<Map<String, Object>> rows) throws Exception {
            var body = new java.util.HashMap<String, Object>();
            body.put("slip", Map.of("giver", "A", "taker", "B", "rows", rows));
            body.put("slots", List.of());
            var request = mapper.convertValue(body, Class.forName("generated.d.model."
                    + Character.toUpperCase(service.charAt(0)) + service.substring(1) + "Request"));
            return runtime.executeGeneratedService("d." + service, request);
        }
    }
}
