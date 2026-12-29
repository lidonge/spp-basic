package com.servpp.sdk.basic;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.FailureClassification;
import java.io.ObjectOutputStream;
import java.net.ConnectException;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Infrastructure failures and unknown outcomes answer 503 on native, Spring and TypeScript. The failures the targets
 * share are built once here; what the native target answers for each is measured by running FailureClassification
 * (UNKNOWN, INFRA, or NONE for a failure without either retry signal), never written by hand. The Spring cells
 * (InfrastructureFailuresSpringTest) read the serialized failures and the native verdicts and run with
 * -Dspp.spring.verifyGeneratedProjects=true; the TypeScript cells (infrastructure.test.ts) build the same failures in
 * the shape a Node driver throws them (a network error code, a PostgreSQL SQLSTATE) and run when
 * SPP_TS_TEST_DATABASE_URL is set. A commit the database did not confirm is an unknown outcome on every target: native
 * (ExampleJdbcFaultsTest), Spring and TypeScript each fail a real commit in their cells.
 */
public class FailureStatusAlignTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final Path FIXTURE = Path.of("src/test/resources/rest-status").toAbsolutePath();

    /** The shared failures, by name; the TypeScript cells use the same names. */
    static Map<String, Throwable> sharedFailures() {
        var failures = new LinkedHashMap<String, Throwable>();
        failures.put("state-08001", new IllegalStateException("x", new SQLException("Connection to db.internal:5432 refused", "08001")));
        failures.put("state-53300", new SQLException("sorry, too many clients already", "53300"));
        failures.put("state-57P01", new SQLException("terminating connection due to administrator command", "57P01"));
        failures.put("state-40001", new SQLException("could not serialize access", "40001"));
        failures.put("state-23505", new IllegalStateException("x", new SQLException("duplicate key value", "23505")));
        failures.put("state-x08y1", new SQLException("an SQLState that only contains 08", "X08Y1"));
        failures.put("io-refused", new IllegalStateException("x", new ConnectException("Connection refused")));
        failures.put("io-reset", new SocketException("Connection reset"));
        failures.put("io-plain", new java.io.IOException("x"));
        failures.put("timeout", new java.util.concurrent.TimeoutException("slow"));
        failures.put("sql-transient", new java.sql.SQLTransientConnectionException("pool exhausted"));
        failures.put("sql-recoverable", new java.sql.SQLRecoverableException("recover"));
        failures.put("sql-nontransient-connection", new java.sql.SQLNonTransientConnectionException("closed"));
        failures.put("json", new IllegalStateException("Cannot read X", new JsonParseException(null, "bad stored json")));
        failures.put("json-and-infra", new IllegalStateException("Cannot read X",
                new JsonParseException(null, "bad reply", new SQLException("Connection refused", "08001"))));
        failures.put("illegal-argument", new IllegalArgumentException("x"));
        failures.put("illegal-state", new IllegalStateException("SOME_CODE"));
        var a = new IllegalStateException("a");
        var b = new IllegalStateException("b", a);
        a.initCause(b);
        failures.put("cycle", a);
        var c = new IllegalStateException("c");
        var d = new SQLException("Connection refused", "08001", c);
        c.initCause(d);
        failures.put("cycle-infra", c);
        return failures;
    }

    /** What the native target answers, measured. */
    static Map<String, String> nativeVerdicts(Map<String, Throwable> failures) {
        var verdicts = new TreeMap<String, String>();
        failures.forEach((name, failure) -> verdicts.put(name, switch (FailureClassification.classify(failure)) {
            case OUTCOME_UNKNOWN -> "UNKNOWN";
            case INFRA_UNAVAILABLE -> "INFRA";
            default -> "NONE";
        }));
        return verdicts;
    }

    @Test public void theNativeVerdictsAreMeasured() {
        var verdicts = nativeVerdicts(sharedFailures());
        // Guards against an empty or one-sided table; the values themselves come from the classifier.
        assertTrue(verdicts.toString(), verdicts.containsValue("INFRA") && verdicts.containsValue("NONE"));
        assertEquals(sharedFailures().keySet().size(), verdicts.size());
    }

    private Path source() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("limits.spp", "limits.spptest", "limits.app")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        Path rules = source.resolve("limits.spp");
        Files.writeString(rules, Files.readString(rules)
                .replace("Enum Rej {", "Enum Rej { MEMBER_TRANSACTION_REQUIRED,")
                .replace("String mode;", "String mode; Rej reason; decimal(5,2) small; decimal(5,2,HALF_UP) rounded; decimal(5,2)? optional; decimal(5,2) expanded; decimal bare; decimal(5,2,HALF_UP) widened; decimal(5,2)[] parts; long big;")
                .replace("atomic check gate(Row) {", """
                        atomic check gate(Row) {
                            require(row.mode != "deny", Rej.MEMBER_TRANSACTION_REQUIRED);
                            require(row.mode != "dynamic", row.reason);
                            require(row.mode != "carith" || 100 / row.divisor > 0, Rej.LIMIT_EXCEEDED);
                            require(row.mode != "crem" || 100 % row.divisor >= 0, Rej.LIMIT_EXCEEDED);
                            require(row.mode != "cround" || (100 / row.divisor).roundHalfUp(0) > 0, Rej.LIMIT_EXCEEDED);
                            if (row.mode == "cprec") { decimal(5,2) wide = row.divisor * 1000; require(wide > 0, Rej.LIMIT_EXCEEDED); }
                            if (row.mode == "clong") { long huge = row.divisor * 100000000000000000; require(huge > 0, Rej.LIMIT_EXCEEDED); }
                        """)
                .replace("if (row.mode == \"arith\") { row.amount = 100 / row.divisor; }", """
                        if (row.mode == "arith") { row.amount = 100 / row.divisor; }
                            if (row.mode == "rem") { row.amount = 100 % row.divisor; }
                            if (row.mode == "round") { row.amount = (100 / row.divisor).roundHalfUp(0); }
                            if (row.mode == "prec") { row.small = row.divisor * 1000; }
                            if (row.mode == "long") { row.big = row.divisor * 100000000000000000; }
                        """));
        // Store request members through the owner's built-in insert, as in the stored-collection suites.
        Files.writeString(source.resolve("limits.spp"), """

                atomic check passes(Row) {
                    require(row.mode != "skip", Rej.LIMIT_EXCEEDED);
                    require(row.mode != "divide" || 100 / row.divisor > 0, Rej.LIMIT_EXCEEDED);
                    if (row.mode == "overflow") { decimal(5,2) wide = row.divisor * 1000; require(wide > 0, Rej.LIMIT_EXCEEDED); }
                }
                Scenario guarded(Row) { passes(row) { spread(row); }; transaction { insertRow; } }
                Contract Batch { String id; }
                Entity Shelf { String code; long revs; Block[] blocks ordered by pos unique; }
                Role Block { String blockNo; long pos; }
                atomic calculate putBlock(Shelf, Block) { shelf.blocks += block; }
                Scenario openShelf(Batch, Shelf) { transaction { insertShelf; } }
                Scenario addBlock(Batch, Shelf, Block) { transaction { putBlock; updateShelf; } }
                Entity Rack { String code; Slot[] slots ordered by slotNo unique; }
                Role Slot { String slotNo; long pos; }
                atomic calculate putSlot(Rack, Slot) { rack.slots += slot; }
                Scenario openRack(Batch, Rack) { transaction { insertRack; } }
                Scenario addSlot(Batch, Rack, Slot) { transaction { putSlot; updateRack; } }
                Entity Pot { String code; quantum decimal(15,2) free; quantum decimal(5,2) held; }
                quantum update shiftPot(Pot, Row) { pot.free -> pot.held : 100 / row.divisor; }
                Scenario movePot(Pot, Row) { transaction { insertPot; shiftPot bounds { pot.free: [null, null]; pot.held: [null, null]; }; } }
                quantum update shiftPot2(Pot, Row) { pot.free -> pot.held : 100 / row.divisor; pot.held -> pot.free : 1; }
                Scenario movePot2(Pot, Row) { transaction { insertPot; shiftPot2 bounds { pot.free: [null, null]; pot.held: [null, null]; }; } }
                Scenario movePot3(Pot, Row) { transaction { insertPot; shiftPot bounds { pot.free: [null, null]; pot.held: [null, 500]; }; } }
                Scenario movePot4(Pot, Row) { transaction { insertPot; shiftPot2 bounds { pot.free: [null, null]; pot.held: [null, 500]; }; } }
                """, java.nio.file.StandardOpenOption.APPEND);
        Path app = source.resolve("limits.app");
        Files.writeString(app, Files.readString(app)
                .replace("tables contracts", """
                        transactions { default at resource limitsResource; }
                        tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } table POTS(Pot) { primarykey(Pot.code); } table RACKS(Rack) { primarykey(Rack.code); } }
                        tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
                        tables contracts""")
                .replace("row.divisor=body.divisor", "row.divisor=body.divisor, row.small=body.small")
                .replace("amount=row.amount", "amount=row.amount, small=row.small")
                .replace("open; place;", "open; place; guarded; openShelf; addBlock; movePot; movePot2; movePot3; movePot4; openRack; addSlot;")
                .replace("expose open;", "expose open; expose guarded; expose openShelf; expose movePot; expose movePot2; expose movePot3; expose movePot4; expose openRack;"));
        return source;
    }

    private static void phy(Path source, String datasource, String driver) throws Exception {
        Files.writeString(source.resolve("limits.phy"), """
                domain limits;
                phy { environment testing {
                    numeric {
                        override Row.expanded with decimal(10,4);
                        override Row.bare with decimal(10,4);
                        override Row.widened with decimal(10,4);
                    }
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend limitsDb { adapter localJdbc; at limitsResource; repository records; quantumStore values;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                    quantumStore values { adapter jdbcQuantum; config datasourceUrl = "%1$s"; config driverClassName = "%2$s";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "limits_journal"; config valueTable = "limits_values"; }
                } }
                """.formatted(datasource, driver));
    }

    /** The generated envelope routes receive the same JSON on all three targets. */
    private static final String REQUESTS = """
            [
              ["/api/limits.openShelf", {"batch":{"id":"B"},"shelf":{"code":"A","blocks":[{"pos":1}]}}, "MEMBER_KEY_REQUIRED"],
              ["/api/limits.openShelf", {"batch":{"id":"B"},"shelf":{"code":"B","blocks":[{"blockNo":"","pos":1}]}}, "MEMBER_KEY_REQUIRED"],
              ["/api/limits.openShelf", {"batch":{"id":"B"},"shelf":{"code":"C","blocks":[{"blockNo":"1","pos":1},{"blockNo":"2","pos":1}]}}, "MEMBER_WRITE_FAILED"],
              ["/api/limits.open", {"row":{"code":"deny","mode":"deny"}}, "MEMBER_TRANSACTION_REQUIRED"],
              ["/api/limits.open", {"row":{"code":"d1","mode":"dynamic"}}, "REJECTION_CODE_REQUIRED"],
              ["/api/limits.open", {"row":{"code":"d2","mode":"dynamic","reason":"ACCOUNT_FROZEN"}}, "ACCOUNT_FROZEN"],
              ["/api/limits.guarded", {"row":{"code":"g1","mode":"divide","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.guarded", {"row":{"code":"g2","mode":"overflow","divisor":1}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"a1","mode":"arith","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"c1","mode":"carith","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"r1","mode":"rem","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"r2","mode":"crem","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"r3","mode":"round","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"r4","mode":"cround","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"o1","mode":"prec","divisor":1000}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"o2","mode":"cprec","divisor":1000}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"o3","mode":"long","divisor":1000}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.open", {"row":{"code":"o4","mode":"clong","divisor":1000}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.movePot", {"pot":{"code":"P1"},"row":{"code":"u1","divisor":0}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.movePot", {"pot":{"code":"Q1","free":1000,"held":999},"row":{"code":"u2","divisor":1}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.movePot2", {"pot":{"code":"Q2","free":1000,"held":999},"row":{"code":"u3","divisor":1}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.movePot3", {"pot":{"code":"Q3","free":1000,"held":999},"row":{"code":"u4","divisor":1}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              ["/api/limits.movePot4", {"pot":{"code":"Q4","free":1000,"held":999},"row":{"code":"u5","divisor":1}}, "QUANTUM_AMOUNT_ARITHMETIC"]
            ]
            """;

    /** Request, then the expected rejection or the fields to check in both the reply and the stored row. */
    private static final String DECIMAL_REQUESTS = """
            [
              [{"row":{"code":"p1","mode":"plain","small":12345.67}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              [{"row":{"code":"p2","mode":"plain","small":1.234}}, {"small":"1.23","optional":null}],
              [{"row":{"code":"p3","mode":"plain","small":-1.239,"rounded":1.235}}, {"small":"-1.23","rounded":"1.24"}],
              [{"row":{"code":"p4","mode":"plain","rounded":999.995}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              [{"row":{"code":"p5","mode":"plain","optional":"1.239"}}, {"optional":"1.23"}],
              [{"code":"p6","mode":"plain","small":1.239}, {"small":"1.23"}, "/limits/place"],
              [{"row":{"code":"p8","mode":"plain","expanded":12345.67899}}, {"expanded":"12345.6789"}],
              [{"row":{"code":"p9","mode":"plain","expanded":1000000}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              [{"row":{"code":"p10","mode":"plain","parts":[1.239,null,-2.349]}}, {"parts":[1.23,null,-2.34]}],
              [{"row":{"code":"p11","mode":"plain","parts":[1,1000]}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              [{"code":"p12","mode":"plain","small":1000}, "QUANTUM_AMOUNT_ARITHMETIC", "/limits/place"],
              [{"row":{"code":"p13","mode":"plain","bare":-12345.67899}}, {"bare":"-12345.6789"}],
              [{"row":{"code":"p14","mode":"plain","bare":1000000}}, "QUANTUM_AMOUNT_ARITHMETIC"],
              [{"row":{"code":"p15","mode":"plain","widened":12345.675}}, {"widened":{"echo":"12345.68","stored":"12345.6800"}}],
              [{"row":{"code":"p16","mode":"plain","widened":99999999.995}}, "QUANTUM_AMOUNT_ARITHMETIC"]
            ]
            """;

    /**
     * Writes a database CHECK constraint refuses: a contract row, a member of a system-wide key (Shelf.blocks) and a
     * member of an owner-scoped array (Rack.slots). A storage constraint is no tagged business rejection, so every
     * target answers the unclassified 500 INTERNAL_ERROR without the database text. Each target first adds
     * CHECK (... <> 'bad') to ROWS.CODE and to every member link key (constraintDdl and its Spring and TypeScript twins).
     */
    private static final String CONSTRAINT_REQUESTS = """
            [
              ["/api/limits.open", {"row":{"code":"bad","mode":"plain"}}],
              ["/api/limits.openShelf", {"batch":{"id":"B"},"shelf":{"code":"K","blocks":[{"blockNo":"bad","pos":1}]}}],
              ["/api/limits.openRack", {"batch":{"id":"B"},"rack":{"code":"K","slots":[{"slotNo":"bad","pos":1}]}}],
              ["/api/limits.open", {"row":{"code":"n1","mode":"plain","divisor":100000}}]
            ]
            """;

    /** Adds the CHECK constraints CONSTRAINT_REQUESTS runs into on an H2 database; returns how many it added. */
    static int constraintDdl(java.sql.Connection connection) throws SQLException {
        var columns = new java.util.ArrayList<String[]>();
        try (var statement = connection.createStatement(); var found = statement.executeQuery(
                "SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = CURRENT_SCHEMA AND"
                        + " (LOWER(COLUMN_NAME) = 'member_key' OR (LOWER(TABLE_NAME) = 'rows' AND LOWER(COLUMN_NAME) = 'code'))")) {
            while (found.next()) columns.add(new String[]{found.getString(1), found.getString(2)});
        }
        try (var statement = connection.createStatement()) {
            for (var column : columns)
                statement.execute("ALTER TABLE \"" + column[0] + "\" ADD CHECK (\"" + column[1] + "\" <> 'bad')");
        }
        narrowDivisor(connection);
        return columns.size();
    }

    /**
     * A database-side numeric limit (SQLSTATE 22003) is technical on every target: 500 INTERNAL_ERROR, never the
     * caller's amount rejection. ROWS.DIVISOR becomes SMALLINT, so an int the S++ type accepts overflows the column.
     */
    static void narrowDivisor(java.sql.Connection connection) throws SQLException {
        String table = null, column = null;
        try (var statement = connection.createStatement(); var found = statement.executeQuery(
                "SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = CURRENT_SCHEMA AND"
                        + " LOWER(TABLE_NAME) = 'rows' AND LOWER(COLUMN_NAME) = 'divisor'")) {
            if (found.next()) { table = found.getString(1); column = found.getString(2); }
        }
        assertTrue("ROWS.DIVISOR", table != null);
        try (var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE \"" + table + "\" ALTER COLUMN \"" + column + "\" SET DATA TYPE SMALLINT");
        }
    }

    @Test public void nativeEnvelopeFailures() throws Exception {
        Path source = source();
        String url = "jdbc:h2:mem:limitsHttp;DB_CLOSE_DELAY=-1";
        phy(source, url, "org.h2.Driver");
        var database = new com.servpp.service.jdbc.DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        NativeHttpApp.run(temporary, source, "limits.spptest", "com.servpp.generated.LimitsAppApplication", database,
                (client, port, loader) -> {
            var json = new ObjectMapper();
            for (var cell : json.readTree(REQUESTS)) {
                String path = cell.get(0).asText();
                String code = cell.get(2).asText();
                var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                        .header("Content-Type", "application/json")
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(cell.get(1).toString())).build();
                var reply = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
                System.out.println("MATRIX|native|" + path + "|" + code + "|" + reply.statusCode() + "|" + reply.body());
                assertEquals(reply.body(), 400, reply.statusCode());
                assertEquals(reply.body(), code, json.readTree(reply.body()).path("error").asText());
            }
            try (var connection = database.getConnection()) {
                var mismatches = new java.util.ArrayList<String>();
                for (var cell : json.readTree(DECIMAL_REQUESTS)) {
                    String path = cell.path(2).asText("/api/limits.open");
                    var reply = EnumRequestTargetsTest.post(client, port, path, cell.get(0).toString());
                    String code = cell.get(0).findPath("code").asText();
                    var expected = cell.get(1);
                    var body = json.readTree(reply.body());
                    var echoed = cell.has(2) ? body : body.at("/participants/row");
                    System.out.println("MATRIX|native|decimal|" + code + "|" + reply.statusCode() + "|" + body);
                    try (var statement = connection.prepareStatement("SELECT * FROM ROWS WHERE CODE = ?")) {
                        statement.setString(1, code);
                        try (var row = statement.executeQuery()) {
                            if (expected.isTextual()) {
                                if (reply.statusCode() != 400 || !expected.equals(body.get(cell.has(2) ? "code" : "error")) || row.next())
                                    mismatches.add(code + " rejected without a write");
                            } else if (reply.statusCode() != 200 || !row.next()) {
                                mismatches.add(code + " accepted and stored");
                            } else {
                                for (var field : expected.properties()) {
                                    String name = field.getKey();
                                    if (field.getValue().isArray()) {
                                        assertEquals(code, field.getValue(), echoed.path(name));
                                        continue;
                                    }
                                    var expectedValue = field.getValue();
                                    String value = expectedValue.isObject() ? expectedValue.path("echo").asText() : expectedValue.asText(null);
                                    String stored = expectedValue.isObject() ? expectedValue.path("stored").asText() : value;
                                    if (!java.util.Objects.equals(value, echoed.path(name).asText(null))
                                            || !java.util.Objects.equals(stored, row.getString(name)))
                                        mismatches.add(code + " " + name + " expected " + value);
                                }
                            }
                        }
                    }
                }
                assertEquals(List.of(), mismatches);
                assertTrue("ROWS.CODE and the two member links", constraintDdl(connection) >= 3);
            }
            for (var cell : json.readTree(CONSTRAINT_REQUESTS)) {
                var reply = EnumRequestTargetsTest.post(client, port, cell.get(0).asText(), cell.get(1).toString());
                System.out.println("MATRIX|native|" + cell.get(0).asText() + "|CHECK|" + reply.statusCode() + "|" + reply.body());
                assertEquals(reply.body(), 500, reply.statusCode());
                assertEquals(reply.body(), "{\"error\":\"INTERNAL_ERROR\"}", reply.body());
            }
        });
    }

    @Test public void springReplaysThePaymentAfterAReceiptFailure() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("netting.spp", "netting.app", "netting.phy"))
            Files.copy(Path.of("src/test/resources/ts-local-settlement", name), source.resolve(name));
        Path out = temporary.getRoot().toPath().resolve("spring-netting");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "develop", "--out", out.toString()});
        Path test = out.resolve("src/test/java/com/servpp/generated/netting/SettlementReplySpringTest.java");
        Files.createDirectories(test.getParent());
        Files.copy(Path.of("src/test/resources/spring-mybatis/SettlementReplySpringTest.java"), test);
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    @Test public void springAnswersTheSharedFailuresAsNative() throws Exception {
        Path source = source();
        phy(source, "jdbc:h2:mem:limits;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Path out = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        assertTrue("the resolver is emitted", Files.exists(out.resolve("src/main/java/com/servpp/generated/InfrastructureFailures.java")));
        // Only the operator rejects out-of-domain arithmetic (SppMath); no generated service catches other
        // ArithmeticExceptions (representation, generator defects) to turn them into a business rejection.
        try (var files = Files.walk(out.resolve("src/main/java"))) {
            var services = files.filter(f -> f.toString().endsWith(".java") && !f.getFileName().toString().startsWith("Spp")).toList();
            assertTrue(services.toString(), services.stream().anyMatch(f -> f.getFileName().toString().equals("BusinessRules.java")));
            for (var file : services)
                assertTrue(file.toString(), !Files.readString(file).contains("catch (ArithmeticException"));
        }
        var failures = sharedFailures();
        Path resources = Files.createDirectories(out.resolve("src/test/resources"));
        Files.writeString(resources.resolve("envelope-requests.json"), REQUESTS);
        Files.writeString(resources.resolve("decimal-requests.json"), DECIMAL_REQUESTS);
        Files.writeString(resources.resolve("constraint-requests.json"), CONSTRAINT_REQUESTS);
        try (var stream = new ObjectOutputStream(Files.newOutputStream(resources.resolve("failure-vectors.ser")))) {
            stream.writeObject(failures);
        }
        var properties = new StringBuilder();
        nativeVerdicts(failures).forEach((name, verdict) -> properties.append(name).append('=').append(verdict).append('\n'));
        Files.writeString(resources.resolve("failure-vectors.properties"), properties.toString());
        Path test = out.resolve("src/test/java/com/servpp/generated/limits/InfrastructureFailuresSpringTest.java");
        Files.createDirectories(test.getParent());
        Files.copy(Path.of("src/test/resources/spring-mybatis/InfrastructureFailuresSpringTest.java"), test);
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    @Test public void typeScriptAnswersTheSharedFailuresAsNative() throws Exception {
        verifyTypeScriptFailures(source());
    }

    @Test public void unrelatedOrderKeyKeepsExplicitRejectionsUnchanged() throws Exception {
        Path source = source();
        Path app = source.resolve("limits.app");
        Files.writeString(app, Files.readString(app).replace("open; place; guarded;",
                "open; idempotency key(row.code) facts(row.mode) window 3 days place; guarded;"));
        verifyTypeScriptFailures(source);
    }

    private void verifyTypeScriptFailures(Path source) throws Exception {
        phy(source, "jdbc:postgresql://localhost/limits", "org.postgresql.Driver");
        Path out = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        assertTrue("the filter is emitted", Files.exists(out.resolve("src/infrastructure.ts")));
        String bootstrap = Files.readString(out.resolve("src/bootstrap.ts"));
        assertTrue(bootstrap, bootstrap.contains("new InfrastructureFilter(app.getHttpAdapter())"));
        assertTrue(bootstrap, bootstrap.contains("dialect: confirmingOutcomes(new PostgresDialect("));
        Files.writeString(out.resolve("envelope-requests.json"), REQUESTS);
        Files.writeString(out.resolve("decimal-requests.json"), DECIMAL_REQUESTS);
        Files.writeString(out.resolve("constraint-requests.json"), CONSTRAINT_REQUESTS);
        Files.writeString(out.resolve("failure-vectors.json"), new ObjectMapper().writeValueAsString(nativeVerdicts(sharedFailures())));
        Files.copy(FIXTURE.resolve("infrastructure.test.ts"), out.resolve("infrastructure.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(out, "infrastructure", false);
        if (System.getenv("SPP_TS_TEST_DATABASE_URL") != null)
            System.out.println("HTTP failure responses verified on PostgreSQL");
    }

    /**
     * A project of several domains: each domain's outcome.ts marks an unknown outcome through the root infrastructure
     * module, so every domain folder forwards to it and the project type-checks (npm ci and tsc, no database needed).
     */
    @Test public void aProjectOfSeveralDomainsWithAFailHandlerTypeChecks() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts-domains");
        Main.run(new String[]{"build", "--target", "ts-nest", "--environment", "develop", "--source",
                Path.of("src/test/resources/ts-local-application/source").toAbsolutePath().toString(), "--out", out.toString()});
        Path domain = out.resolve("src/domains/orders");
        assertTrue("the fixture has a fail handler", Files.readString(domain.resolve("outcome.ts")).contains("from \"./infrastructure\""));
        assertTrue("the domain forwards to the root module", Files.readString(domain.resolve("infrastructure.ts"))
                .contains("export * from '../../infrastructure';"));
        // tsc needs no database: the type check runs on every machine with node
        Path log = out.resolve("tsc.log");
        try { new ProcessBuilder("npm", "--version").redirectErrorStream(true).start().waitFor(); }
        catch (java.io.IOException notInstalled) {
            org.junit.Assume.assumeTrue("node/npm is not installed: the TypeScript type check is skipped", false);
        }
        for (var command : List.of(List.of("npm", "ci", "--no-audit", "--no-fund"), List.of("npx", "tsc", "--noEmit"))) {
            var process = new ProcessBuilder(command).directory(out.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.MINUTES)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new AssertionError("Timed out: " + command + "\n" + Files.readString(log));
            }
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
    }
}
