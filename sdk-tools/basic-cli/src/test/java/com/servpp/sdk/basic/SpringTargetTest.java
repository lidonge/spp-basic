package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import static org.junit.Assert.*;

public class SpringTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void appSqlReadsTheBalanceAtItsSourcePosition() throws Exception {
        Path source = temporary.newFolder("ordered-query").toPath();
        Files.copy(Path.of("src/test/resources/spring-mybatis/transfer/transfercase.phy"), source.resolve("transfercase.phy"));
        Files.writeString(source.resolve("transfercase.spp"), """
                domain transfercase;
                Entity Stock { String code; long marker; quantum long free; quantum long held; }
                Contract Snapshot { String code; long held; long marker; }
                Contract Order { long quantity; }
                quantum update reserve(Stock, Order) { stock.free -> stock.held : order.quantity; }
                atomic calculate mark(Stock) { stock.marker = stock.marker + 1; }
                atomic query readStockSql(Snapshot);
                Scenario reserveTwice(Stock, Order, Snapshot) {
                    transaction {
                        findStock;
                        reserve bounds { stock.free: [0, null]; };
                        mark;
                        updateStock;
                        readStockSql;
                        reserve bounds { stock.free: [0, null]; };
                    }
                }
                """);
        Files.writeString(source.resolve("transfercase.app"), """
                domain transfercase;
                @updateMerge(tableNames="STOCK") { }
                application transferApp {
                    environment develop { deploy transfercase; transactions { mode: LOCAL; resource: localDatabase; } }
                }
                tables entities { table STOCK(Stock) { primarykey(Stock.code); } }
                scope { local { query snapshot using mybatis "stock.xml#balance" readStockSql; } }
                web { expose reserveTwice; }
                """);
        Files.writeString(source.resolve("stock.xml"), """
                <?xml version="1.0" encoding="UTF-8" ?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="fixture.Stock">
                    <select id="balance" resultType="result">
                        SELECT CODE, HELD, MARKER FROM STOCK WHERE CODE = #{snapshot.code}
                    </select>
                </mapper>
                """);
        Path output = temporary.getRoot().toPath().resolve("ordered-query-project");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        Path code = output.resolve("src/main/java/example/client/SppUpdateBoundary.java");
        assertTrue(Files.readString(code).contains("SppTxRows.flushBeforeSql();"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = output.resolve("src/test/java/example/client/BalanceOrderTest.java");
            Files.createDirectories(test.getParent());
            Files.writeString(test, """
                    package example.client;

                    import example.client.transfercase.Order;
                    import example.client.transfercase.ReserveTwiceService;
                    import example.client.transfercase.Snapshot;
                    import example.client.transfercase.Stock;
                    import org.junit.jupiter.api.Test;
                    import org.springframework.beans.factory.annotation.Autowired;
                    import org.springframework.boot.test.context.SpringBootTest;
                    import org.springframework.jdbc.core.JdbcTemplate;
                    import static org.junit.jupiter.api.Assertions.*;

                    @SpringBootTest
                    class BalanceOrderTest {
                        @Autowired ReserveTwiceService reservations;
                        @Autowired JdbcTemplate db;

                        @Test void queryReadsTheFirstTransferAndLaterRejectionRollsBackTheFlush() {
                            db.update("INSERT INTO STOCK (CODE, FREE, HELD, MARKER, SPP_REVISION) VALUES ('A', 20, 0, 0, 'initial')");
                            db.execute("SET QUERY_STATISTICS TRUE");
                            var stock = new Stock();
                            stock.setCode("A");
                            var order = new Order();
                            order.setQuantity(5L);
                            var snapshot = new Snapshot();
                            snapshot.setCode("A");
                            reservations.reserveTwice(stock, order, snapshot);
                            assertEquals(5L, snapshot.getHeld());
                            assertEquals(1L, snapshot.getMarker());
                            assertEquals(10L, held());
                            assertEquals(2L, db.queryForObject("SELECT SUM(EXECUTION_COUNT) FROM INFORMATION_SCHEMA.QUERY_STATISTICS"
                                    + " WHERE SQL_STATEMENT LIKE 'UPDATE \\"STOCK\\"%'", Long.class));

                            order.setQuantity(6L);
                            var rejected = assertThrows(BusinessException.class,
                                    () -> reservations.reserveTwice(stock, order, snapshot));
                            assertTrue(rejected.isBoundRejection());
                            assertEquals(10L, held());
                            assertEquals(1L, db.queryForObject("SELECT MARKER FROM STOCK", Long.class));
                        }

                        private long held() {
                            return db.queryForObject("SELECT HELD FROM STOCK WHERE CODE = 'A'", Long.class);
                        }
                    }
                    """);
            verify(output);
        }
    }

    @Test public void ordinarySameRowUpdatesRequireExplicitOptIn() throws Exception {
        var source = temporary.newFolder("ordinary-update").toPath();
        Files.writeString(source.resolve("window.phy"), """
                domain transfercase;
                phy {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:window"; config driverClassName = "org.h2.Driver"; }
                    backend windowDb { adapter localJdbc; at localDatabase; repository records;
                        config datasourceUrl = "jdbc:h2:mem:window"; config driverClassName = "org.h2.Driver"; }
                }
                """);
        Files.writeString(source.resolve("window.spp"), """
                domain transfercase;
                Entity Window { String code; long lowerBound; long upperBound; }
                Contract BoundsChange { long low; long high; }
                atomic query readWindow(Window);
                atomic update saveWindow(Window);
                atomic calculate raiseLower(Window, BoundsChange) { window.lowerBound = boundsChange.low; }
                atomic calculate raiseUpper(Window, BoundsChange) { window.upperBound = boundsChange.high; }
                Scenario adjust(Window, BoundsChange) {
                    transaction { readWindow; raiseLower; saveWindow; raiseUpper; saveWindow; }
                }
                """);
        String app = """
                domain transfercase;
                %s
                application transferApp {
                    environment develop { deploy transfercase; transactions { mode: LOCAL; resource: localDatabase; } }
                }
                tables entities { table WINDOWS(Window) { primarykey(Window.code); } }
                transactions { default at resource localDatabase; }
                scope { local {
                    repository window where (code == window.code) using records readWindow;
                    persist window update keys (code) saveWindow;
                } }
                web { expose adjust; }
                """;
        for (boolean merge : List.of(false, true)) {
            Files.writeString(source.resolve("window.app"), app.formatted(merge ? "@updateMerge(tableNames=\"WINDOWS\") { }" : ""));
            Path output = temporary.getRoot().toPath().resolve("window-" + merge);
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                    "--out", output.toString(), "--package", "example.client"});
            String mapper = Files.readString(output.resolve("src/main/resources/mappers/WindowMapper.xml"));
            assertEquals(merge, mapper.contains("id=\"sppMergeUpdate\""));
            if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
                Path test = output.resolve("src/test/java/example/client/WindowUpdateTest.java");
                Files.createDirectories(test.getParent());
                Files.writeString(test, """
                        package example.client;

                        import example.client.transfercase.AdjustService;
                        import example.client.transfercase.BoundsChange;
                        import example.client.transfercase.Window;
                        import org.junit.jupiter.api.Test;
                        import org.springframework.beans.factory.annotation.Autowired;
                        import org.springframework.boot.test.context.SpringBootTest;
                        import org.springframework.dao.DataIntegrityViolationException;
                        import org.springframework.jdbc.core.JdbcTemplate;
                        import static org.junit.jupiter.api.Assertions.*;

                        @SpringBootTest
                        class WindowUpdateTest {
                            @Autowired AdjustService service;
                            @Autowired JdbcTemplate db;

                            @Test void preservesFactsAndRevisionChecks() {
                                db.update("INSERT INTO WINDOWS (CODE, LOWERBOUND, UPPERBOUND, SPP_REVISION) VALUES ('A', 0, 1, 'initial')");
                                db.execute("SET QUERY_STATISTICS TRUE");
                                var window = new Window();
                                window.setCode("A");
                                var change = new BoundsChange();
                                change.setLow(2L);
                                change.setHigh(3L);
                                service.adjust(window, change);
                                assertEquals(2L, db.queryForObject("SELECT LOWERBOUND FROM WINDOWS", Long.class));
                                assertEquals(3L, db.queryForObject("SELECT UPPERBOUND FROM WINDOWS", Long.class));
                                assertEquals(%dL, db.queryForObject("SELECT SUM(EXECUTION_COUNT) FROM INFORMATION_SCHEMA.QUERY_STATISTICS"
                                        + " WHERE SQL_STATEMENT LIKE 'UPDATE \\"WINDOWS\\"%%'", Long.class));
                                if (%b) {
                                    db.update("UPDATE WINDOWS SET LOWERBOUND = 0, UPPERBOUND = 1");
                                    db.execute("ALTER TABLE WINDOWS ADD CHECK (LOWERBOUND <= UPPERBOUND)");
                                    assertThrows(DataIntegrityViolationException.class, () -> service.adjust(window, change));
                                    assertEquals(0L, db.queryForObject("SELECT LOWERBOUND FROM WINDOWS", Long.class));
                                    assertEquals(1L, db.queryForObject("SELECT UPPERBOUND FROM WINDOWS", Long.class));
                                }
                            }
                        }
                        """.formatted(merge ? 1 : 2, !merge));
                verify(output);
            }
        }
    }

    @Test public void localBindingVersionAndConditionalLoopCanShareAnApplication() throws Exception {
        Path source = temporary.newFolder("vault").toPath();
        Files.copy(Path.of("src/test/resources/spring-mybatis/transfer/transfercase.phy"), source.resolve("vault.phy"));
        Files.writeString(source.resolve("vault.spp"), """
                domain transfercase;
                Entity Bin short bin { String code; business("Edit count") long version; quantum long free; quantum long held; }
                Contract Request short request { long qty; Date start; Bin[] input; }
                atomic calculate choose(Request);
                atomic calculate chooseSmall(Request) { Date d = request.start; long yearPart = d.year; request.qty = yearPart; }
                atomic update ensure(Bin);
                atomic update save(Bin);
                atomic calculate fillBins(Bin[], Request) { bins = request.input; }
                quantum update hold(Bin[], Request) {
                    for (Bin b : bins) { if (request.qty > 0) { b.free -> b.held : request.qty; } }
                }
                Scenario revise(Bin, Request) { findBin; choose; transaction { ensure; save; } }
                Scenario book(Bin[], Request) {
                    fillBins;
                    transaction { hold bounds { bins.free: [0, null]; bins.held: [0, null]; }; }
                }
                """);
        Files.writeString(source.resolve("vault.app"), """
                domain transfercase;
                application transferApp { environment develop { deploy transfercase; transactions { mode: LOCAL; resource: localDatabase; } } }
                tables entities { table VAULT(Bin) { primarykey(Bin.code); } }
                transactions { default at resource localDatabase; }
                bind choose to transfercase.chooseSmall;
                scope { local { persist bin insertIfAbsent keys (code) ensure; persist bin update keys (code) compareVersion(bin.version) advanceVersion save; } }
                web { expose book; expose revise; }
                """);
        Path output = temporary.getRoot().toPath().resolve("vault-out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", output.toString()});
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            var sources = new StringBuilder();
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) sources.append(Files.readString(file));
            assertTrue(sources.toString().contains("Math.incrementExact("));
            int nested = sources.indexOf("transactions.nested(");
            int duplicate = sources.indexOf("catch (DuplicateKeyException", nested);
            assertTrue(nested >= 0 && duplicate > nested);
            assertTrue(sources.substring(nested, duplicate).contains("binMapper.sppWrittenBaseline("));
            assertTrue(sources.toString().contains("chooseSmall("));
            assertTrue(sources.toString().contains(".stage("));
            assertTrue(sources.toString().contains("SppDates.year("));
            assertTrue(sources.toString().contains("SppCollections.iterable(request.getInput())"));
            assertFalse(sources.toString().contains("SppDates.year(localD) == null"));
        }
    }

    @Test public void playedIntegerBalanceUsesEveryKeyColumn() throws Exception {
        Path source = temporary.newFolder("stock").toPath();
        Files.copy(Path.of("src/test/resources/spring-mybatis/transfer/transfercase.phy"), source.resolve("stock.phy"));
        Files.writeString(source.resolve("stock.spp"), """
                domain transfercase;
                Entity Bin { String site; String sku; quantum long free; quantum long held; }
                Role Stock short stock { String depot; String item; quantum long free; quantum long held; }
                Contract Order short order { long qty; }
                quantum update reserve(Stock, Order) { stock.free -> stock.held : order.qty; }
                Scenario book(Stock, Order) {
                    transaction { reserve bounds { stock.free: [0, null]; stock.held: [0, null]; }; }
                }
                Scenario open(Bin, Order) { transaction { insertBin; } }
                """);
        Files.writeString(source.resolve("stock.app"), """
                domain transfercase;
                application transferApp { environment develop { deploy transfercase; transactions { mode: LOCAL; resource: localDatabase; } } }
                tables entities { table BINS(Bin) { primarykey(Bin.site, Bin.sku); } }
                transactions { default at resource localDatabase; }
                play Stock by transfercase.Bin { depot = site; item = sku; free = free; held = held; }
                scope { local { book; open; } }
                web { expose book; }
                """);
        Path output = temporary.getRoot().toPath().resolve("stock-out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", output.toString()});
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            var sources = new StringBuilder();
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) sources.append(Files.readString(file));
            assertTrue(sources.toString().contains("sppLock(stock.getDepot(), stock.getItem())"));
            assertTrue(sources.toString().contains("compositeKey(stock.getDepot(), stock.getItem())"));
        }
    }

    static Path numberedTickets(TemporaryFolder temporary) throws Exception {
        Path source = temporary.newFolder("tickets").toPath();
        Files.writeString(source.resolve("tickets.phy"), """
                domain transfercase;
                phy {
                    repository records { adapter jdbcObjectRepository; config default = true;
                        config datasourceUrl = "jdbc:h2:mem:tickets"; config driverClassName = "org.h2.Driver"; }
                    backend ticketDb { adapter localJdbc; at localDatabase; repository records;
                        config datasourceUrl = "jdbc:h2:mem:tickets"; config driverClassName = "org.h2.Driver"; }
                }
                """);
        Files.writeString(source.resolve("tickets.spp"), """
                domain transfercase;
                Entity Ticket { business("Ticket number") String code; String title; }
                Contract Order { String title; }
                atomic update issue(Ticket);
                Scenario register(Ticket, Order) { transaction { issue; } }
                """);
        Files.writeString(source.resolve("tickets.app"), """
                domain transfercase;
                application transferApp { environment develop { deploy transfercase; transactions { mode: LOCAL; resource: localDatabase; } } }
                tables entities { table TICKETS(Ticket) { primarykey(Ticket.code); } }
                transactions { default at resource localDatabase; }
                scope { local { persist ticket insert keys (code) number(ticket.code, "TK") issue; } }
                web { expose register; }
                """);
        return source;
    }

    @Test public void explicitNumberedInsertAssignsBeforeKeyValidation() throws Exception {
        Path source = numberedTickets(temporary);
        Path output = temporary.getRoot().toPath().resolve("tickets-out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", output.toString()});
        try (var files = Files.walk(output)) {
            var service = files.filter(file -> file.toString().endsWith("RegisterWrites.java")).findFirst().orElseThrow();
            String code = Files.readString(service);
            int assign = code.indexOf("NumberService.assign(");
            assertTrue(code, assign >= 0 && assign < code.indexOf("PERSISTENCE_MISSING_KEY"));
        }
    }

    @Test public void namedBeforeCanOwnAnExplicitPersistenceCall() throws Exception {
        Path source = numberedTickets(temporary);
        Path phy = source.resolve("tickets.phy");
        Files.writeString(phy, Files.readString(phy).replace("phy {", """
                phy {
                    technical service background {
                        implementation: "com.servpp.service.technical.DurableAsyncService";
                        config fsync = "${spp.async.fsync:true}";
                    }
                """));
        Files.writeString(source.resolve("tickets.app"), """
                technical services { background; }
                intercept issue { before: background; }
                """, java.nio.file.StandardOpenOption.APPEND);
        Path output = temporary.getRoot().toPath().resolve("detached-out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", output.toString()});
        String code = Files.readString(output.resolve("src/main/java/com/servpp/generated/transfercase/IssueInterception.java"));
        assertTrue(code, code.contains("PROPAGATION_REQUIRES_NEW"));
        assertTrue(code, code.contains("new DurableAsyncService()"));
        assertTrue(code, code.contains("hook.configure(") && code.contains("spp.async.fsync"));
        assertTrue(code, code.contains("hook.bindBatch(") && code.contains(".sppInsertBatch(rows)"));
        assertTrue(code, code.contains("NumberService.assign(") && code.contains("hook.intercept(")
                && code.indexOf("NumberService.assign(") < code.indexOf("hook.intercept("));
        assertTrue(code, code.contains("PERSISTENCE_MISSING_KEY"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void emitsStandaloneServiceMapperAndTranslatedSuite() throws Exception {
        Path source = temporary.newFolder("source").toPath();
        for (String name : List.of("transfercase.spp", "transfercase.app", "transfercase.phy", "transfer.spptest")) {
            try (var input = getClass().getResourceAsStream("/spring-mybatis/transfer/" + name)) {
                Files.copy(Objects.requireNonNull(input, name), source.resolve(name));
            }
        }
        Files.writeString(source.resolve("z-journal.spptest"), """
                domain transfercase;
                application transferApp;
                test "Only a committed transfer appears in the request journal" scenario submitPayment {
                    given DebitAccount "D1" { balance = 12.50 }
                    given CreditAccount "C1" { balance = 90.00 }
                    request { debit = { accountId = "D1" }; credit = { accountId = "C1" }; payment = { amount = 5.50 } }
                    expect accepted;
                    expect journal count 1;
                    expect transfer DebitAccount "D1".balance -> CreditAccount "C1".balance : 5.50;
                    request { debit = { accountId = reply.debit.accountId }; credit = { accountId = reply.credit.accountId }; payment = { amount = 5.00 } }
                    expect rejected QUANTUM_BOUND_REJECTED;
                    expect journal count 0;
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("emitted");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client", "--group-id", "example.group"});
        String pom = Files.readString(output.resolve("pom.xml"));
        assertTrue(pom.contains("<groupId>example.group</groupId>"));
        assertTrue(pom.contains("<java.version>21</java.version>"));
        assertFalse(pom.contains("appframe"));
        String service = Files.readString(output.resolve("src/main/java/example/client/transfercase/SubmitPaymentService.java"));
        assertTrue(service.replaceAll("\\s+", " ").contains("@Transactional public SubmitPaymentRequest submitPayment"));
        String settlement = Files.readString(output.resolve("src/main/java/example/client/transfercase/SubmitPaymentSettlement.java"));
        assertTrue(settlement.contains("debitAccountMapper.sppMoved("));
        assertTrue(settlement.indexOf("debitAccountMapper.sppMoved(") < settlement.indexOf("creditAccountMapper.sppMoved("));
        String xml = Files.readString(output.resolve("src/main/resources/mappers/DebitAccountMapper.xml"));
        assertTrue(xml.contains("WHERE \"ACCOUNTID\" = #{id}"));
        assertTrue(xml.contains("\"BALANCE\" = \"BALANCE\" - #{amount}"));
        String tests = Files.readString(output.resolve("src/test/java/example/client/transfercase/TransferDestinationCeilingRollsTheDebitBackTest.java"));
        assertTrue(tests.contains("Destination ceiling rolls the debit back"));
        assertTrue(tests.contains("SELECT \\\"BALANCE\\\" FROM \\\"SOURCE_ACCOUNTS\\\""));
        assertTrue(settlement.contains(".recordTransfer("));
        String preview = Files.readString(output.resolve("src/main/java/example/client/transfercase/PreviewPaymentService.java"));
        assertFalse(preview.contains("UnitOfWork"));
        assertFalse(preview.contains("SppParticipants"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            for (String name : List.of("TransferWireFormatTest.java", "ResourceWireFormatTest.java")) {
                Path test = output.resolve("src/test/java/example/client/transfercase/" + name);
                try (var input = getClass().getResourceAsStream("/spring-mybatis/" + name)) {
                    Files.copy(Objects.requireNonNull(input), test);
                }
            }
            verify(output);
        }
    }

    @Test public void emitsScopedServiceCalls() throws Exception {
        Path source = temporary.newFolder("scoped-calls").toPath();
        for (String name : List.of("scoped.spp", "scoped.app", "scoped.phy", "scoped.spptest")) {
            try (var input = getClass().getResourceAsStream("/spring-mybatis/scoped-calls/" + name)) {
                Files.copy(Objects.requireNonNull(input, name), source.resolve(name));
            }
        }
        Files.writeString(source.resolve("scoped.app"), "\n@rejectionStatus(DENIED=\"403\") { }\n",
                java.nio.file.StandardOpenOption.APPEND);
        Path output = temporary.getRoot().toPath().resolve("emitted");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        Path domain = output.resolve("src/main/java/com/servpp/generated/scoped");
        String controller = Files.readString(domain.resolve("WriteAndRollbackController.java"));
        assertTrue(controller, controller.contains("responseCode = \"403\""));
        assertTrue(controller, controller.contains("description = \"DENIED\""));
        assertTrue(controller, controller.contains("application/problem+json"));
        assertTrue(Files.readString(domain.resolve("GuardService.java")).contains("BusinessException.checkPassed("));
        assertTrue(Files.readString(domain.resolve("ReadItemService.java")).contains("item.setId(readKey0)"));
        assertTrue(Files.readString(domain.resolve("WriteAndContinueTransaction.java")).contains("break serial"));
        assertTrue(Files.readString(domain.resolve("WriteAndRollbackTransaction.java")).contains("BusinessRules.permitted("));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void convertsMissingNumericBranchesToZeroInOrdinaryLocals() throws Exception {
        Path source = temporary.newFolder("nullable-choice").toPath();
        Files.writeString(source.resolve("limits.spp"), """
                domain limits;
                Contract Quote {
                    boolean capped;
                    decimal(10,2)? ceiling;
                    decimal(10,2)? chosen;
                    decimal(10,2) applied;
                }
                atomic calculate choose(Quote) {
                    decimal(10,2) cap = quote.capped ? 5 : quote.ceiling;
                    quote.chosen = cap;
                    quote.applied = cap == null ? 1 : cap;
                }
                readonly Scenario preview = choose;
                """);
        Files.writeString(source.resolve("limits.app"), """
                domain limits;
                application limitsApp { environment develop { deploy limits; } }
                """);
        Files.writeString(source.resolve("limits.spptest"), """
                domain limits;
                application limitsApp;
                test "A missing ceiling becomes zero in the ordinary decimal local" scenario preview {
                    request { quote = { capped = false } }
                    expect accepted;
                    expect reply.quote.chosen == 0;
                    expect reply.quote.chosen != null;
                    expect reply.quote.applied == 0;
                    request { quote = { capped = false; ceiling = 0 } }
                    expect accepted;
                    expect reply.quote.chosen == 0;
                    expect reply.quote.applied == 0;
                    request { quote = { capped = true } }
                    expect accepted;
                    expect reply.quote.chosen == 5;
                    expect reply.quote.applied == 5;
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("nullable-choice-output");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        String rules = Files.readString(output.resolve("src/main/java/com/servpp/generated/limits/BusinessRules.java"));
        assertTrue(rules, rules.contains("SppMath.decimal(quote.getCeiling())"));
        assertFalse(rules, rules.contains("quote.getCeiling() == null"));
        String quote = Files.readString(output.resolve("src/main/java/com/servpp/generated/limits/Quote.java"));
        assertTrue(quote.contains("RequiredMode.NOT_REQUIRED"));
        assertTrue(quote.contains("RequiredMode.REQUIRED"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void settlesRepeatedCollectionLegsWithMemberBounds() throws Exception {
        Path source = temporary.newFolder("collection-settlement").toPath();
        Files.writeString(source.resolve("settlement.spp"), """
                domain settlement;
                Entity Account short account, accounts {
                    String accountKey;
                    int ledger;
                    long floor;
                    quantum long balance;
                }
                Role Leg {
                    String sourceKey;
                    int sourceLedger;
                    String destinationKey;
                    int destinationLedger;
                    long amount;
                }
                Contract Posting {
                    Leg[] legs;
                }
                quantum update move(Posting, Account[]) {
                    for (Leg leg : posting.legs) {
                        Account source = accounts[accountKey == leg.sourceKey && ledger == leg.sourceLedger].one;
                        Account destination = accounts[accountKey == leg.destinationKey && ledger == leg.destinationLedger].one;
                        source.balance -> destination.balance : leg.amount;
                    }
                }
                Scenario post(Posting, Account[]) {
                    transaction { move bounds { accounts.balance: [accounts.floor, null]; }; }
                }
                """);
        Files.writeString(source.resolve("settlement.app"), """
                domain settlement;
                application settlementApp {
                    environment develop {
                        deploy settlement;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables entities { table ACCOUNTS(Account) { primarykey(Account.accountKey, Account.ledger); } }
                scope { local { move; post; } }
                """);
        Files.writeString(source.resolve("settlement.phy"), """
                domain settlement;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:spring_collection;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config table = "records";
                    }
                    backend database {
                        adapter localJdbc;
                        at localDatabase;
                        repository records;
                        quantumStore balances;
                        config datasourceUrl = "jdbc:h2:mem:spring_collection;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                    quantumStore balances {
                        adapter jdbcQuantum;
                        config datasourceUrl = "jdbc:h2:mem:spring_collection;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "transfer_journal";
                        config valueTable = "transfer_values";
                    }
                }
                """);
        Files.writeString(source.resolve("settlement.spptest"), """
                domain settlement;
                application settlementApp;
                fixture balances {
                    given Account "spp-composite:QQ.MQ" { balance = 4294967300 }
                    given Account "spp-composite:Qg.Mg" { balance = 0 }
                }
                test "Repeated legs update and journal the same positions" scenario post {
                    use balances;
                    request {
                        posting = { legs = [{ sourceKey = "A"; sourceLedger = 1; destinationKey = "B"; destinationLedger = 2; amount = 4294967296 },
                                            { sourceKey = "B"; sourceLedger = 2; destinationKey = "A"; destinationLedger = 1; amount = 1 }] };
                        accounts = [{ accountKey = "B"; ledger = 2; floor = 0 }, { accountKey = "A"; ledger = 1; floor = 5 }];
                    }
                    expect accepted;
                    expect Account "spp-composite:QQ.MQ".balance == 5;
                    expect Account "spp-composite:Qg.Mg".balance == 4294967295;
                    expect journal count 2;
                    expect transfer Account "spp-composite:QQ.MQ".balance -> Account "spp-composite:Qg.Mg".balance : 4294967296;
                    expect transfer Account "spp-composite:Qg.Mg".balance -> Account "spp-composite:QQ.MQ".balance : 1;
                }
                test "A member floor rejects all legs and leaves the journal empty" scenario post {
                    use balances;
                    request {
                        posting = { legs = [{ sourceKey = "A"; sourceLedger = 1; destinationKey = "B"; destinationLedger = 2; amount = 4294967296 },
                                            { sourceKey = "B"; sourceLedger = 2; destinationKey = "A"; destinationLedger = 1; amount = 1 }] };
                        accounts = [{ accountKey = "B"; ledger = 2; floor = 0 }, { accountKey = "A"; ledger = 1; floor = 6 }];
                    }
                    expect rejected QUANTUM_BOUND_REJECTED;
                    expect Account "spp-composite:QQ.MQ".balance == 4294967300;
                    expect Account "spp-composite:Qg.Mg".balance == 0;
                    expect journal count 0;
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("settlement");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        String service = Files.readString(output.resolve("src/main/java/com/servpp/generated/settlement/PostSettlement.java"));
        assertTrue(service.contains(".includeMember("));
        assertTrue(service.contains(".compositeKey("));
        assertTrue(service.contains(".getFloor()"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void omitsOnlyUnsupportedTestsWhenTheCliPropertyIsEnabled() throws Exception {
        Path source = temporary.newFolder("scoped").toPath();
        for (String name : List.of("scoped.spp", "scoped.app", "scoped.phy", "scoped.spptest")) {
            try (var input = getClass().getResourceAsStream("/spring-mybatis/scoped-calls/" + name)) {
                Files.copy(Objects.requireNonNull(input, name), source.resolve(name));
            }
        }
        // Same domain, two scenarios absent from this deployment.
        try (var input = getClass().getResourceAsStream("/spring-mybatis/app-queries/scoped.spptest")) {
            Files.copy(Objects.requireNonNull(input), source.resolve("queries.spptest"));
        }
        Path output = temporary.getRoot().toPath().resolve("partial");
        String[] args = {"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", output.toString()};
        String key = "spp.spring.skipUnsupportedTests";
        String previous = System.clearProperty(key);
        try {
            if (!"true".equals(System.getenv("SPP_SPRING_SKIP_UNSUPPORTED_TESTS"))) {
                var failure = assertThrows(CompilationException.class, () -> Main.run(args));
                assertEquals("SPRING_TARGET_UNSUPPORTED", failure.code());
            }
            System.setProperty(key, "true");
            var project = (com.fasterxml.jackson.databind.JsonNode) Main.run(args).get("project");
            assertEquals(5, project.path("testCount").asInt());
            var skipped = project.path("skippedTests");
            assertEquals(2, skipped.size());
            assertTrue(skipped.get(0).asText().contains("queries.spptest"));
            assertTrue(skipped.get(0).asText().contains("byRepository"));
            assertTrue(skipped.get(1).asText().contains("bySql"));
            try (var files = Files.walk(output.resolve("src/test/java"))) {
                assertEquals(5, files.filter(file -> file.toString().endsWith("Test.java")).count());
            }
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test public void emitsLocalAppQueries() throws Exception {
        Path source = temporary.newFolder("app-queries").toPath();
        Files.createDirectory(source.resolve("mappers"));
        for (String name : List.of("scoped.spp", "scoped.app", "scoped.phy", "scoped.spptest", "mappers/items.xml")) {
            try (var input = getClass().getResourceAsStream("/spring-mybatis/app-queries/" + name)) {
                Files.copy(Objects.requireNonNull(input, name), source.resolve(name));
            }
        }
        Path output = temporary.getRoot().toPath().resolve("emitted");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        String mapper = Files.readString(output.resolve("src/main/resources/mappers/custom/ReadWithSqlQuery.xml"));
        assertTrue(mapper.contains("resultType=\"com.servpp.generated.scoped.Item\""));
        assertTrue(mapper.contains("#{item.label}"));
        assertTrue(mapper.contains("ORDER BY \"ID\" DESC"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void privateScenariosAndUnitCasesUseTheSameParticipants() throws Exception {
        Path source = Path.of("src/test/resources/spring-mybatis/labels").toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve("labels");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--out", output.toString()});
        Path main = output.resolve("src/main/java/com/servpp/generated/labels");
        assertFalse(Files.exists(main.resolve("PreviewController.java")));
        assertFalse(Files.exists(main.resolve("InspectLabelController.java")));
        String rules = Files.readString(main.resolve("BusinessRules.java"));
        assertTrue(rules.contains("SppText.length(localText)"));
        assertTrue(rules.replaceAll("\\s+", "").contains("SppText.length(SppCollections.atOf("));
        String fixture = Files.readString(output.resolve("src/test/java/com/servpp/generated/labels/LabelsTestFixture.java"));
        assertTrue(fixture.contains("TestScenarioEndpoint"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void preservesEnumFallbackWireValues() throws Exception {
        Path source = temporary.newFolder("enum-fallback").toPath();
        for (String name : List.of("wires.spp", "wires.app", "wires.spptest")) {
            try (var input = getClass().getResourceAsStream("/spring-mybatis/enum-fallback/" + name)) {
                Files.copy(Objects.requireNonNull(input, name), source.resolve(name));
            }
        }
        Path output = temporary.getRoot().toPath().resolve("emitted");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        String status = Files.readString(output.resolve("src/main/java/com/servpp/generated/wires/Status.java"));
        assertTrue(status.contains("if (code == null) return MISSING;"));
        assertTrue(status.contains("default -> new Status(OTHER.member, code);"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void preservesNativeFactDefaultsAndIntegralAssignment() throws Exception {
        Path source = temporary.newFolder("fact-defaults").toPath();
        Files.writeString(source.resolve("facts.spp"), """
                domain valuescase;
                Contract Result { boolean confirmed; long quantity; }
                atomic calculate determineQuantity(Result) { result.quantity = 3 / 2; }
                readonly Scenario describe(Result) { determineQuantity; }
                """);
        Files.writeString(source.resolve("facts.app"), """
                domain valuescase;
                scope { local { describe; } }
                web { expose describe; }
                """);
        Files.writeString(source.resolve("facts.spptest"), """
                domain valuescase;
                test "An omitted flag is false and the quotient truncates" scenario describe {
                    request { result = {} }
                    expect accepted;
                    expect reply.result.confirmed == false;
                    expect reply.result.quantity == 1;
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("emitted");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        Path domain = output.resolve("src/main/java/com/servpp/generated/valuescase");
        assertTrue(Files.readString(domain.resolve("Result.java")).contains("private Boolean confirmed = false"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void emitsSameTableTransferWithKeyOrderedLocks() throws Exception {
        Path source = temporary.newFolder("concurrent-source").toPath();
        Files.writeString(source.resolve("ledger.spp"), """
                domain ledger;
                const long CEILING = 999999999999999;
                Entity Account {
                    business("Account number") String accountId;
                    String label;
                    quantum decimal(18,2) balance;
                }
                Role SourceAccount short debit {
                    business("Debit account number") String accountId;
                    String label;
                    quantum decimal(18,2) balance;
                }
                Role DestinationAccount short credit {
                    business("Credit account number") String accountId;
                    String label;
                    quantum decimal(18,2) balance;
                }
                take Account as SourceAccount { mapsame; }
                take Account as DestinationAccount { mapsame; }
                Contract TransferOrder short order { decimal(18,2) amount; }
                quantum update move(SourceAccount, DestinationAccount, TransferOrder) {
                    debit.balance -> credit.balance : order.amount;
                }
                /** Transfer between two accounts using source bounds. */
                Scenario transfer(SourceAccount, DestinationAccount, TransferOrder) {
                    transaction { move bounds { debit.balance: [0, null]; credit.balance: [null, CEILING]; }; }
                }
                readonly Scenario readAccount(SourceAccount) {
                    findSourceAccount;
                    identify(debit);
                }
                """);
        Files.writeString(source.resolve("ledger.app"), """
                domain ledger;
                application ledgerApp {
                    environment develop {
                        deploy ledger;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables entities { table ACCOUNTS(Account) { primarykey(Account.accountId); } }
                scope { local { move; transfer; readAccount; } }
                @parameter(path="balances/{accountId}", method="GET", tag="Balances") { readAccount; }
                web { expose transfer; expose readAccount; }
                """);
        try (var input = getClass().getResourceAsStream("/spring-mybatis/transfer/transfercase.phy")) {
            String physics = new String(Objects.requireNonNull(input).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            Files.writeString(source.resolve("ledger.phy"), physics.replace("domain transfercase;", "domain ledger;"));
        }
        Files.writeString(source.resolve("lookup.spptest"), """
                domain ledger;
                application ledgerApp;
                test "Lookup hydrates the existing role from storage" scenario readAccount {
                    given Account "a" { label = "saved"; balance = 25.00 }
                    request { debit = { accountId = "a"; label = "caller" } }
                    expect accepted;
                    expect reply.debit.label == "saved";
                    expect reply.debit.balance == 25.00;
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("concurrent");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String entry = Files.readString(output.resolve("src/main/java/example/client/ledger/TransferService.java"));
        assertTrue(entry.contains("/** Transfer between two accounts using source bounds. */"));
        String service = Files.readString(output.resolve("src/main/java/example/client/ledger/TransferSettlement.java"));
        assertTrue(service.contains("compare(debit.getAccountId(), credit.getAccountId())"));
        assertTrue(service.contains("if (rowOrder == 0)"));
        assertTrue(service.contains("new BigDecimal(\"999999999999999\")"));
        String lookup = Files.readString(output.resolve("src/main/java/example/client/ledger/SourceAccountStore.java"));
        assertTrue(lookup.contains("participant.setLabel"));
        assertTrue(lookup.contains("participant.setBalance"));
        String controller = Files.readString(output.resolve("src/main/java/example/client/ledger/ReadAccountController.java"));
        assertTrue(controller.contains("@GetMapping(\"/ledger/balances/{accountId}\")"));
        assertTrue(controller.contains("Tag(name = \"Balances\")"));
        String transfer = Files.readString(output.resolve("src/main/java/example/client/ledger/TransferController.java"));
        assertTrue(transfer.contains("description = \"Transfer between two accounts using source bounds.\""));
        assertTrue(transfer.contains("description = \"Credit account number\""));
        assertTrue(transfer.contains("RequiredMode.REQUIRED"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = output.resolve("src/test/java/example/client/ledger/ConcurrentTransferTest.java");
            Files.createDirectories(test.getParent());
            try (var input = getClass().getResourceAsStream("/spring-mybatis/ConcurrentTransferTest.java")) {
                Files.copy(Objects.requireNonNull(input), test);
            }
            verify(output);
        }
    }

    @Test public void rendersExactIntegerLiteralsAtJavaTypeBoundaries() throws Exception {
        var expressions = new SpringExpressions(null, java.util.Map.of());
        var literal = new com.servpp.lang.models.app.expr.Literal();
        literal.setValue("2147483648");
        assertEquals("2147483648L", expressions.value(literal));
        literal.setValue("-9223372036854775808");
        assertEquals("-9223372036854775808L", expressions.value(literal));
        literal.setValue("9223372036854775808");
        assertEquals("new java.math.BigInteger(\"9223372036854775808\")", expressions.value(literal));
        assertEquals("new BigDecimal(\"9223372036854775808\")", expressions.bound(literal));
    }

    @Test public void delegatesScalarQuantumTransferInTheCallerTransaction() throws Exception {
        Path source = temporary.newFolder("cross-domain-transfer").toPath();
        for (String name : List.of("transfercase.spp", "transfercase.app", "transfercase.phy")) {
            try (var input = getClass().getResourceAsStream("/spring-mybatis/transfer/" + name)) {
                String content = new String(Objects.requireNonNull(input, name).readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                if (name.endsWith(".app")) content = content
                        .replace("deploy transfercase;", "deploy transfercase; deploy checkout;")
                        .replace("expose previewPayment;", "expose openAccounts; expose previewPayment;");
                Files.writeString(source.resolve(name), content);
            }
        }
        Files.writeString(source.resolve("checkout.spp"), """
                domain checkout;
                Reference DebitAccount from transfercase.DebitAccount {
                    business("Source account number") String accountId;
                    quantum decimal(18,2) balance;
                }
                Reference CreditAccount from transfercase.CreditAccount {
                    business("Destination account number") String accountId;
                    quantum decimal(18,2) balance;
                }
                Reference Payment from transfercase.Payment {
                    decimal(18,2) gross;
                    decimal(18,2) amount;
                }
                atomic update settle(DebitAccount, CreditAccount, Payment);
                Scenario pay(DebitAccount, CreditAccount, Payment) {
                    transaction {
                        settle bounds { debitAccount.balance: [0, null]; creditAccount.balance: [null, 100]; };
                    }
                }
                """);
        Files.writeString(source.resolve("checkout.app"), """
                domain checkout;
                bind settle to transfercase.moveBalance;
                scope { local { pay; } }
                web { expose pay; }
                """);
        Path output = temporary.getRoot().toPath().resolve("cross-domain");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String caller = Files.readString(output.resolve("src/main/java/example/client/checkout/PayService.java"));
        assertTrue(caller.contains(".moveBalance("));
        String provider = Files.readString(output.resolve("src/main/java/example/client/transfercase/TransfercaseProviders.java"));
        assertTrue(provider.contains("Propagation.MANDATORY"));
        assertTrue(provider.contains("creditAccountMapper.sppLock("));
        assertTrue(provider.contains("debitAccountMapper.sppLock("));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = output.resolve("src/test/java/example/client/CrossDomainTransferTest.java");
            Files.createDirectories(test.getParent());
            Files.writeString(test, """
                    package example.client;

                    import java.math.BigDecimal;
                    import org.junit.jupiter.api.Test;
                    import org.springframework.beans.factory.annotation.Autowired;
                    import org.springframework.boot.test.context.SpringBootTest;
                    import org.springframework.jdbc.core.JdbcTemplate;
                    import example.client.checkout.PayService;
                    import example.client.checkout.CreditAccount;
                    import example.client.checkout.DebitAccount;
                    import example.client.checkout.Payment;

                    import static org.junit.jupiter.api.Assertions.*;

                    @SpringBootTest
                    class CrossDomainTransferTest {
                        @Autowired PayService checkout;
                        @Autowired JdbcTemplate db;

                        @Test void boundsFailureRollsBackBothDomains() {
                            db.update("INSERT INTO SOURCE_ACCOUNTS (ACCOUNTID, BALANCE) VALUES ('D1', 12.50)");
                            db.update("INSERT INTO DESTINATION_ACCOUNTS (ACCOUNTID, BALANCE) VALUES ('C1', 90.00)");
                            var debit = new DebitAccount();
                            debit.setAccountId("D1");
                            var credit = new CreditAccount();
                            credit.setAccountId("C1");
                            var payment = new Payment();
                            payment.setAmount(new BigDecimal("5.50"));
                            checkout.pay(debit, credit, payment);
                            assertEquals(new BigDecimal("7.00"), debit.getBalance());
                            assertEquals(new BigDecimal("95.50"), credit.getBalance());
                            assertEquals(new BigDecimal("7.00"), balance("SOURCE_ACCOUNTS", "D1"));
                            assertEquals(new BigDecimal("95.50"), balance("DESTINATION_ACCOUNTS", "C1"));
                            assertThrows(BusinessException.class, () -> checkout.pay(debit, credit, payment));
                            assertEquals(new BigDecimal("7.00"), balance("SOURCE_ACCOUNTS", "D1"));
                            assertEquals(new BigDecimal("95.50"), balance("DESTINATION_ACCOUNTS", "C1"));
                        }

                        private BigDecimal balance(String table, String account) {
                            return db.queryForObject("SELECT BALANCE FROM " + table + " WHERE ACCOUNTID = ?",
                                    BigDecimal.class, account);
                        }
                    }
                    """);
            verify(output);
        }
    }

    @Test public void batchesCollectionQuantumRowsInsideTheCallerTransaction() throws Exception {
        Path source = temporary.newFolder("collection-transfer").toPath();
        Files.writeString(source.resolve("warehouse.spp"), """
                domain warehouse;
                Role Stock {
                    business("Stock identifier") String sku;
                    quantum int available;
                    quantum int reserved;
                }
                Contract Shipment { String sku; int quantity; }
                Contract Order { Shipment[] lines; }
                quantum update reserveStock(Stock[], Order) {
                    for (Stock item : stocks) {
                        for (Shipment shipment : order.lines) {
                            if (item.sku == shipment.sku) {
                                item.available -> item.reserved : shipment.quantity;
                            }
                        }
                    }
                }
                """);
        Files.writeString(source.resolve("warehouse.app"), """
                domain warehouse;
                @updateMerge(tableNames="STOCK") { }
                application warehouseApp {
                    environment develop {
                        deploy warehouse;
                        deploy checkout;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables roles { table STOCK(Stock) { primarykey(Stock.sku); } }
                scope { local { reserveStock; } }
                """);
        try (var input = getClass().getResourceAsStream("/spring-mybatis/transfer/transfercase.phy")) {
            String physics = new String(Objects.requireNonNull(input).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            Files.writeString(source.resolve("warehouse.phy"), physics.replace("domain transfercase;", "domain warehouse;"));
        }
        Files.writeString(source.resolve("checkout.spp"), """
                domain checkout;
                Reference Stock from warehouse.Stock {
                    business("Stock identifier") String sku;
                    quantum int available;
                    quantum int reserved;
                }
                Reference Shipment from warehouse.Shipment { String sku; int quantity; }
                Enum Outcome { REJECTED }
                Reference Order from warehouse.Order { Shipment[] lines; }
                Contract Disposition { Outcome outcome; }
                atomic calculate markRejected(Disposition) { disposition.outcome = Outcome.REJECTED; }
                atomic update reserveStock(Stock[], Order);
                Scenario ship(Stock[], Order) {
                    transaction { reserveStock bounds { stocks.available: [0, null]; stocks.reserved: [0, null]; }; }
                }
                Scenario tryShip(Stock[], Order, Disposition) {
                    transaction { reserveStock bounds { stocks.available: [0, null]; stocks.reserved: [0, null]; }; }
                    fail(disposition) {
                        if (ResultInfo.failure.recoveryStatus == "ROLLED_BACK") { markRejected; }
                    }
                }
                """);
        Files.writeString(source.resolve("checkout.app"), """
                domain checkout;
                bind reserveStock to warehouse.reserveStock;
                scope { local { ship; } }
                web { expose ship; expose tryShip; }
                """);
        Path output = temporary.getRoot().toPath().resolve("batch");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String provider = Files.readString(output.resolve("src/main/java/example/client/warehouse/WarehouseProviders.java"));
        assertTrue(provider.contains("Propagation.MANDATORY"));
        assertTrue(provider.indexOf("settlement.lock()") < provider.indexOf("settlement.apply("));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = output.resolve("src/test/java/example/client/CollectionSettlementTest.java");
            Files.createDirectories(test.getParent());
            Files.writeString(test, """
                    package example.client;

                    import java.util.List;
                    import example.client.checkout.ShipService;
                    import example.client.checkout.TryShipService;
                    import example.client.checkout.Disposition;
                    import example.client.checkout.Order;
                    import example.client.checkout.Outcome;
                    import example.client.checkout.Shipment;
                    import example.client.checkout.Stock;
                    import org.junit.jupiter.api.Test;
                    import org.springframework.beans.factory.annotation.Autowired;
                    import org.springframework.boot.test.context.SpringBootTest;
                    import org.springframework.jdbc.core.JdbcTemplate;

                    import static org.junit.jupiter.api.Assertions.*;

                    @SpringBootTest
                    class CollectionSettlementTest {
                        @Autowired org.springframework.transaction.PlatformTransactionManager manager;
                        @Autowired example.client.warehouse.StockMapper mapper;
                        @Autowired org.apache.ibatis.session.SqlSessionFactory sessions;

                        @org.apache.ibatis.plugin.Intercepts(@org.apache.ibatis.plugin.Signature(
                            type = org.apache.ibatis.executor.Executor.class, method = "update",
                            args = {org.apache.ibatis.mapping.MappedStatement.class, Object.class}))
                        static class Updates implements org.apache.ibatis.plugin.Interceptor {
                            int count;

                            public Object intercept(org.apache.ibatis.plugin.Invocation call) throws Throwable {
                                var statement = (org.apache.ibatis.mapping.MappedStatement) call.getArgs()[0];
                                if (statement.getSqlCommandType() == org.apache.ibatis.mapping.SqlCommandType.UPDATE) count++;
                                return call.proceed();
                            }
                        }

                        @Autowired ShipService checkout;
                        @Autowired TryShipService tryShip;
                        @Autowired JdbcTemplate db;

                        @Test void aggregatesMatchesAndRollsBackEarlierRowsWhenALaterGuardFails() {
                            db.update("INSERT INTO STOCK (SKU, AVAILABLE, RESERVED) VALUES ('A', 12, 0), ('B', 9, 0)");
                            var a = stock("A");
                            var b = stock("B");
                            var order = new Order();
                            order.setLines(List.of(shipment("A", 2), shipment("A", 3), shipment("B", 4)));
                            checkout.ship(List.of(b, a), order);
                            assertEquals(7, a.getAvailable());
                            assertEquals(4, b.getReserved());
                            assertEquals(List.of(7, 5), balances());
                            assertEquals(2, journalSize());

                            order.setLines(List.of(shipment("A", 2), shipment("B", 6)));
                            var failure = assertThrows(BusinessException.class, () -> checkout.ship(List.of(b, a), order));
                            assertEquals("QUANTUM_BOUND_REJECTED", failure.getMessage());
                            assertEquals(List.of(7, 5), balances());
                            assertEquals(2, journalSize());

                            var disposition = new Disposition();
                            tryShip.tryShip(List.of(b, a), order, disposition);
                            assertEquals(Outcome.REJECTED, disposition.getOutcome());
                            var result = disposition.getResultInfo();
                            assertEquals("FAILED", result.getStatus());
                            assertTrue(result.getHandled());
                            assertEquals("ROLLED_BACK", result.getFailure().getRecoveryStatus());
                            assertEquals("QUANTUM_SETTLEMENT", result.getFailure().getPhase());
                            assertEquals("reserveStock", result.getFailure().getServiceName());
                            assertEquals("-1", result.getFailure().getActualValue());
                            assertEquals("0", result.getFailure().getMinimum());
                            assertEquals(List.of(7, 5), balances());
                            assertEquals(2, journalSize());

                            var updates = new Updates();
                            sessions.getConfiguration().addInterceptor(updates);
                            var transaction = new org.springframework.transaction.support.TransactionTemplate(manager);
                            order.setLines(List.of(shipment("A", 2)));
                            transaction.executeWithoutResult(status -> {
                                checkout.ship(List.of(a), order);
                                var mark = SppTxRows.mark();
                                checkout.ship(List.of(a), order);
                                assertEquals(3, mapper.sppFresh("A").getAvailable());
                                SppTxRows.reset(mark);
                                assertEquals(5, mapper.sppFresh("A").getAvailable());
                                var held = mapper.sppHeld(true, List.of(mapper.sppLock("A")));
                                assertEquals(7, held.getFirst().getReserved());
                                checkout.ship(List.of(a), order);
                                assertEquals(3, a.getAvailable());
                                assertEquals(9, a.getReserved());
                                assertEquals(List.of(7, 5), balances());
                                assertEquals(0, updates.count);
                            });
                            assertEquals(1, updates.count);
                            assertEquals(List.of(3, 5), balances());
                            assertEquals(9, mapper.findById("A").getReserved());
                            assertEquals(4, journalSize());

                            // A later call sees the first debit. Reject before commit and discard the whole transaction.
                            var rejected = assertThrows(BusinessException.class, () -> transaction.executeWithoutResult(status -> {
                                checkout.ship(List.of(a), order);
                                checkout.ship(List.of(a), order);
                                fail("The second transfer must reject inside the transaction");
                            }));
                            assertTrue(rejected.isBoundRejection());
                            assertEquals(1, updates.count);
                            assertEquals(List.of(3, 5), balances());
                            assertEquals(4, journalSize());
                        }

                        private List<Integer> balances() {
                            return db.queryForList("SELECT AVAILABLE FROM STOCK ORDER BY SKU", Integer.class);
                        }

                        private int journalSize() {
                            return db.queryForObject("SELECT COUNT(*) FROM SPP_TRANSFER_JOURNAL", Integer.class);
                        }

                        private static Stock stock(String sku) {
                            var stock = new Stock();
                            stock.setSku(sku);
                            return stock;
                        }

                        private static Shipment shipment(String sku, int quantity) {
                            var shipment = new Shipment();
                            shipment.setSku(sku);
                            shipment.setQuantity(quantity);
                            return shipment;
                        }
                    }
                    """);
            verify(output);
        }
    }

    @Test public void preservesIndependentRoleIdentityThroughStoredCollections() throws Exception {
        Path source = temporary.newFolder("role-relationships").toPath();
        Files.writeString(source.resolve("catalogue.spp"), """
                domain catalogue;
                Entity Owner { business("Owner key") String ownerId; }
                Entity Goods { business("Goods key") String sku; }
                Role Line {
                    Owner;
                    Goods;
                    int quantity;
                }
                Contract Basket {
                    business("Basket key") String basketId;
                    Line[] lines;
                }
                Scenario storeBasket(Basket) {
                    transaction { insertLine(basket.lines); insertBasket; }
                }
                Scenario clearBasket(Basket) {
                    findBasket;
                    identify(basket);
                    transaction { deleteLine(basket.lines); }
                }
                """);
        Files.writeString(source.resolve("catalogue.app"), """
                domain catalogue;
                application catalogueApp {
                    environment develop {
                        deploy catalogue;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables entities {
                    table OWNERS(Owner) { primarykey(Owner.ownerId); }
                    table GOODS(Goods) { primarykey(Goods.sku); }
                }
                tables roles {
                    table LINES(Line) {
                        primarykey notnull String lineId;
                        identity independent;
                        performers in LINE_PLAYERS;
                    }
                }
                tables contracts {
                    table BASKETS(Basket) { primarykey(Basket.basketId); }
                }
                scope { local { storeBasket; clearBasket; } }
                web { expose storeBasket; expose clearBasket; }
                """);
        Files.writeString(source.resolve("catalogue.phy"), """
                domain catalogue;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:spring_relationships;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config table = "spare_records";
                    }
                    backend recordsDatabase {
                        adapter localJdbc;
                        at localDatabase;
                        repository records;
                        config datasourceUrl = "jdbc:h2:mem:spring_relationships;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("relationships");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String schema = Files.readString(output.resolve("src/main/resources/schema.sql"));
        assertTrue(schema.contains("CREATE TABLE IF NOT EXISTS \"LINE_PLAYERS\""));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = output.resolve("src/test/java/example/client/catalogue/StoredRoleTest.java");
            Files.createDirectories(test.getParent());
            Files.writeString(test, """
                    package example.client.catalogue;

                    import java.util.ArrayList;
                    import java.util.List;
                    import com.fasterxml.jackson.databind.ObjectMapper;
                    import org.junit.jupiter.api.Test;
                    import org.springframework.beans.factory.annotation.Autowired;
                    import org.springframework.boot.test.context.SpringBootTest;
                    import org.springframework.jdbc.core.JdbcTemplate;
                    import static org.junit.jupiter.api.Assertions.*;

                    @SpringBootTest
                    class StoredRoleTest {
                        @Autowired StoreBasketService storeBasket;
                        @Autowired ClearBasketService clearBasket;
                        @Autowired JdbcTemplate db;
                        @Autowired ObjectMapper json;

                        @Test void cleansLinksUsingIdentityLoadedFromSnapshot() {
                            var owner = new Owner();
                            owner.setOwnerId("owner");
                            var goods = new Goods();
                            goods.setSku("goods");
                            var line = new Line();
                            line.setOwner(owner);
                            line.setGoods(goods);
                            line.setQuantity(2);
                            var basket = new Basket();
                            basket.setBasketId("basket");
                            basket.setLines(new ArrayList<>(List.of(line)));
                            storeBasket.storeBasket(basket);
                            assertNotNull(line.getSppStorageIdentity());
                            assertFalse(json.valueToTree(basket).toString().contains("sppStorageIdentity"));
                            assertEquals(2, count("LINE_PLAYERS"));
                            assertEquals(1, count("LINES"));

                            var empty = new Basket();
                            empty.setBasketId("basket");
                            clearBasket.clearBasket(empty);
                            assertEquals(0, count("LINE_PLAYERS"));
                            assertEquals(0, count("LINES"));
                        }

                        private int count(String table) {
                            return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
                        }
                    }
                    """);
            verify(output);
        }
    }

    @Test public void joinsInferredKeyParticipantQueriesOverCompositeKeys() throws Exception {
        Path source = temporary.newFolder("nested-key-query").toPath();
        Files.writeString(source.resolve("records.spp"), """
                domain records;
                Contract Agreement {
                    business("Agreement identifier") String agreementId;
                }
                Enum EntryState { INITIAL:"new", FINAL:"posted" }
                Role Evidence {
                    String comment;
                }
                Contract Entry {
                    Agreement agreement;
                    int slot;
                    String detail;
                    EntryState state;
                    Evidence[] evidence;
                    long[] amounts;
                }
                atomic query listEntries(key Agreement, Entry[]);
                readonly Scenario readEntries(Agreement, Entry[]) { listEntries; }
                Scenario addAgreement(Agreement) { transaction { insertAgreement; } }
                Scenario addEntry(Entry) { transaction { insertEntry; } }
                """);
        Files.writeString(source.resolve("records.app"), """
                domain records;
                application recordsApp {
                    environment develop {
                        deploy records;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables contracts {
                    table AGREEMENTS(Agreement) { primarykey(Agreement.agreementId); }
                    table ENTRIES(Entry) {
                        primarykey(Entry.agreement, Entry.slot);
                        foreignkey(Entry.agreement) references Agreement;
                        snapshot(Entry.evidence);
                    }
                }
                scope { local { listEntries; } }
                web { expose readEntries; expose addAgreement; expose addEntry; }
                """);
        Files.writeString(source.resolve("records.phy"), """
                domain records;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:spring_nested_keys;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config table = "records";
                    }
                    backend localRecords {
                        adapter localJdbc;
                        at localDatabase;
                        repository records;
                        config datasourceUrl = "jdbc:h2:mem:spring_nested_keys;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                }
                """);
        Files.writeString(source.resolve("records.spptest"), """
                domain records;
                application recordsApp;
                test "Read the slots for a single agreement in key order" scenario readEntries {
                    request addAgreement { agreement = { agreementId = "A" } }
                    expect accepted;
                    request addAgreement { agreement = { agreementId = "B" } }
                    expect accepted;
                    request addEntry { entry = { agreement = { agreementId = "A" }; slot = 2; detail = "second" } }
                    expect accepted;
                    request addEntry { entry = { agreement = { agreementId = "A" }; slot = 1; detail = "first"; state = "posted"; evidence = [{ comment = "saved" }]; amounts = [4294967296, -7] } }
                    expect accepted;
                    request addEntry { entry = { agreement = { agreementId = "B" }; slot = 1; detail = "other" } }
                    expect accepted;
                    request { agreement = { agreementId = "A" } }
                    expect accepted;
                    expect reply.entrys[0].detail == "first";
                    expect reply.entrys[0].agreement.agreementId == "A";
                    expect reply.entrys[0].state == "posted";
                    expect reply.entrys[0].evidence[0].comment == "saved";
                    expect reply.entrys[0].amounts[0] == 4294967296;
                    expect reply.entrys[0].amounts[1] == -7;
                    expect reply.entrys[1].detail == "second";
                    expect reply.entrys.size == 2;
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("nested-query");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String mapper = Files.readString(output.resolve("src/main/resources/mappers/EntryMapper.xml"));
        assertTrue(mapper.contains("LEFT JOIN"));
        assertTrue(mapper.contains("ORDER BY r."));
        assertTrue(mapper.contains("long$ArrayJsonHandler"));
        assertTrue(Files.readString(output.resolve("src/main/resources/schema.sql")).contains("PRIMARY KEY ("));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void emitsCompoundRepositoryPredicatesAndRoleResults() throws Exception {
        Path source = temporary.newFolder("compound-queries").toPath();
        Files.writeString(source.resolve("inventory.spp"), """
                domain inventory;
                Contract Entry short item {
                    String groupCode;
                    String itemCode;
                    int sequence;
                    String detail;
                }
                Role EntryView short result {
                    String groupCode;
                    String itemCode;
                    int sequence;
                    String detail;
                }
                take Entry as EntryView { mapsame; }
                Role Cursor { String groupCode; String itemCode; int sequence; }
                Role Filter { String[] codes; }
                atomic query scan(Cursor start, EntryView[] rows);
                atomic query choose(Filter criteria, EntryView[] rows);
                Scenario addEntry(Entry) { transaction { insertEntry; } }
                readonly Scenario readRange(Cursor, EntryView[]) { scan; }
                readonly Scenario readCodes(Filter, EntryView[]) { choose; }
                """);
        Files.writeString(source.resolve("inventory.app"), """
                domain inventory;
                application inventoryApp {
                    environment develop {
                        deploy inventory;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables contracts {
                    table ENTRIES(Entry) {
                        primarykey(Entry.groupCode, Entry.itemCode, Entry.sequence);
                    }
                }
                scope { local {
                    repository rows where (groupCode == start.groupCode and
                        (itemCode, sequence) >= (start.itemCode, start.sequence)) first 5 descending scan;
                    repository rows where (groupCode in criteria.codes) choose;
                } }
                web { expose addEntry; expose readRange; expose readCodes; }
                """);
        Files.writeString(source.resolve("inventory.phy"), """
                domain inventory;
                phy {
                    repository inventory {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:spring_query_compound;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config table = "records";
                    }
                    backend localRecords {
                        adapter localJdbc;
                        at localDatabase;
                        repository inventory;
                        config datasourceUrl = "jdbc:h2:mem:spring_query_compound;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                }
                """);
        Files.writeString(source.resolve("inventory.spptest"), """
                domain inventory;
                application inventoryApp;
                test "Tuple bounds use the leading component before comparing the sequence" scenario readRange {
                    request addEntry { item = { groupCode = "A"; itemCode = "B"; sequence = 1; detail = "excluded" } }
                    expect accepted;
                    request addEntry { item = { groupCode = "A"; itemCode = "B"; sequence = 2; detail = "equal" } }
                    expect accepted;
                    request addEntry { item = { groupCode = "A"; itemCode = "C"; sequence = 1; detail = "greater" } }
                    expect accepted;
                    request { cursor = { groupCode = "A"; itemCode = "B"; sequence = 2 } }
                    expect accepted;
                    expect reply.results[0].detail == "greater";
                    expect reply.results[1].detail == "equal";
                    expect reply.results.size == 2;
                }
                test "An empty membership list cannot read all records" scenario readCodes {
                    request addEntry { item = { groupCode = "A"; itemCode = "B"; sequence = 1; detail = "saved" } }
                    expect accepted;
                    request { filter = { codes = [] } }
                    expect accepted;
                    expect reply.results.size == 0;
                    request { filter = { codes = ["A", "A"] } }
                    expect accepted;
                    expect reply.results.size == 1;
                    expect reply.results[0].detail == "saved";
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("compound-query-project");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String mapper = Files.readString(output.resolve("src/main/resources/mappers/EntryMapper.xml"));
        assertTrue(mapper.contains(" OR ("));
        assertTrue(mapper.contains("<foreach"));
        assertTrue(mapper.contains("<otherwise>1 = 0</otherwise>"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void emitsProjectedRepositoryWrites() throws Exception {
        Path source = Path.of("src", "test", "resources", "spring-projected-writes").toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve("projected-writes");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        assertTrue(Files.readString(output.resolve("src/main/resources/mappers/EntryMapper.xml"))
                .contains("FOR UPDATE"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void emitsUniqueReadKeysAndExactPhysicalConversions() throws Exception {
        Path source = Path.of("src", "test", "resources", "spring-read-keys").toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve("read-keys");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String mapper = Files.readString(output.resolve("src/main/resources/mappers/EntryMapper.xml"));
        assertTrue(mapper.contains("FETCH FIRST 2 ROWS ONLY"));
        assertTrue(mapper.contains("IS NULL"));
        // A read key outside the int or long range is the caller's amount rejection (400), as on native and TypeScript:
        // no generated service converts with the raw intValueExact or longValueExact (a plain ArithmeticException is 500).
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java") && !f.getFileName().toString().equals("SppMath.java")).toList()) {
                String text = Files.readString(file);
                assertFalse(file.toString(), text.contains(".intValueExact()") || text.contains(".longValueExact()")
                        || text.contains(".shortValueExact()"));
            }
        }
        assertTrue(Files.readString(output.resolve("src/main/java/example/client/inventory/LookupNumberService.java")).contains("SppMath.intExact("));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void emitsCalculationControlsAndDynamicRejections() throws Exception {
        Path source = Path.of("src", "test", "resources", "spring-calculation-controls").toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve("calculation-controls");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client"});
        String rules = Files.readString(output.resolve("src/main/java/example/client/counters/BusinessRules.java"));
        assertTrue(rules.contains("continue;"));
        assertTrue(rules.contains("REJECTION_CODE_REQUIRED"));
        String controller = Files.readString(output.resolve("src/main/java/example/client/counters/CountController.java"));
        assertTrue(controller, controller.contains("List<Row> rows"));
        assertTrue(controller, controller.contains("@PostMapping(\"/counters/count\")"));
        assertTrue(controller, controller.contains("@GetMapping(\"/counters/count\")"));
        assertTrue(controller, java.util.regex.Pattern.compile("responseCode = \"400\",\\s*description = \"LIMIT, MALFORMED_REQUEST\"")
                .matcher(controller).find());
        assertFalse(controller, controller.contains("responseCode = \"422\""));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    static void verifyProject(Path project) throws Exception { new SpringTargetTest().verify(project); }

    @Test public void calculationsUseTheTargetPhysicalDecimal() throws Exception {
        var source = Path.of("src/test/resources/physical-decimal").toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve("physical-decimal");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--out", output.toString(), "--environment", "testing"});
        var rules = Files.readString(output.resolve("src/main/java/com/servpp/generated/amounts/BusinessRules.java"))
                .replaceAll("\\s+", "");
        assertTrue(rules, rules.contains("setAmount(SppMath.capacity(SppMath.decimal(amounts.getInput()).setScale(5,RoundingMode.DOWN),8))"));
        assertTrue(rules, rules.contains("SppMath.divideRounded(SppMath.decimal(amounts.getInput()),newBigDecimal(\"2\"),5,RoundingMode.DOWN)"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    static void verify(Path project) throws Exception {
        String repository = System.getProperty("maven.repo.local");
        var command = new java.util.ArrayList<>(List.of("mvn", "-B", "verify"));
        if (repository != null) command.add("-Dmaven.repo.local=" + repository);
        Path log = project.resolve("verify.log");
        Process maven = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            assertTrue("Emitted Maven project timed out", maven.waitFor(Long.getLong("spp.spring.verifyMinutes", 5L), java.util.concurrent.TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, maven.exitValue());
        } finally {
            if (maven.isAlive()) maven.destroyForcibly();
        }
    }

    @Test public void emitsMultidomainCollectionQueryAndPrefabRoleCall() throws Exception {
        Path source = temporary.newFolder("multidomain").toPath();
        Files.writeString(source.resolve("catalogue.spp"), """
                domain catalogue;
                Enum Rejection { UNCONFIRMED_OFFER }
                Entity Offer {
                    business("Offer identifier") String offerId;
                    boolean active;
                }
                Role SearchCriteria short criteria { boolean active; }
                Contract OfferRegistration short registration { boolean confirmed; }
                Contract StateRevision short revision { boolean active; }
                Reference RemotePrice from pricing.PricedQuote { decimal(18,2) amount; decimal(18,2) fee; }
                atomic query lookupOffers(Offer[], SearchCriteria);
                atomic calculate calculatePrice(RemotePrice);
                atomic check checkRegistration(OfferRegistration) {
                    require(registration.confirmed, Rejection.UNCONFIRMED_OFFER);
                }
                readonly Scenario browse(Offer[], SearchCriteria) {
                    serial { serial { lookupOffers; } }
                }
                Scenario addOffer(Offer, OfferRegistration) { transaction { insertOffer; } }
                Scenario ensureOffer(Offer, OfferRegistration) {
                    findOffer;
                    if (!offer) {
                        checkRegistration;
                        transaction { insertOffer; }
                    }
                }
                Scenario reviseOffer(Offer, StateRevision) {
                    findOffer;
                    identify(offer);
                    setState;
                    transaction { updateOffer; }
                }
                atomic calculate setState(Offer, StateRevision) { offer.active = revision.active; }
                readonly Scenario fetchRemotePrice(RemotePrice) { calculatePrice; }
                """);
        Files.writeString(source.resolve("catalogue.app"), """
                domain catalogue;
                application storefront {
                    environment develop {
                        deploy catalogue;
                        deploy pricing;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables entities {
                    table OFFERS(Offer) {
                        primarykey(Offer.offerId);
                        auto Offer.offerId prefix "OFFER";
                        index byActive(Offer.active);
                    }
                }
                header requestContext {
                    unique String globalSerialNumber;
                    String callMode;
                }
                header responseContext { String status(Default = "OK"); }
                bind calculatePrice to pricing.priceQuote;
                scope {
                    local(in requestContext, out responseContext) {
                        repository offerArray where (active == criteria.active) using records lookupOffers;
                    }
                }
                web { start browse; expose browse; expose addOffer; expose ensureOffer; expose reviseOffer; expose fetchRemotePrice; }
                """);
        Files.writeString(source.resolve("catalogue.phy"), """
                domain catalogue;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:spring_repository_fixture;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config table = "offer_records";
                    }
                    backend localRecords {
                        adapter localJdbc;
                        at localDatabase;
                        repository records;
                        config datasourceUrl = "jdbc:h2:mem:spring_repository_fixture;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                }
                """);
        Files.writeString(source.resolve("pricing.spp"), """
                domain pricing;
                Contract Quote short quote { String reference; decimal(18,2) amount; decimal(18,2) fee; String label; }
                Role PricedQuote short price { decimal(18,2) amount; decimal(18,2) fee; }
                take Quote as PricedQuote { mapsame; }
                prefab decimal(18,2) feeFor(decimal amount) {
                    return (amount / 8).roundHalfUp(2);
                }
                atomic calculate computeFee(PricedQuote) {
                    if (price.amount > 0) {
                        decimal fee = feeFor(price.amount);
                        fee += 0.01;
                        price.fee = fee;
                    }
                }
                atomic calculate priceQuote(PricedQuote) {
                    computeFee(price);
                }
                readonly Scenario preview(Quote) { priceQuote(quote); }
                """);
        Files.writeString(source.resolve("pricing.app"), """
                domain pricing;
                i18n { defaultLocale "en-US"; supportedLocales "en-US", "zh-CN"; }
                template QUOTED = "Fee: USD {amount}.";
                technical services { invocationTrace; }
                intercept services {
                    before: invocationTrace;
                    after: invocationTrace;
                    failure: invocationTrace;
                }
                scope { local { priceQuote; preview; } }
                @parameter(path="quotes/{ref}", method="PUT")
                @payload(request="quote.reference=path.ref, quote.amount=body.amount",
                         response="result.fee=quote.fee, reference=quote.reference, label=quote.label")
                { preview; format quote.label = QUOTED(amount: quote.fee); }
                web { expose preview; }
                """);
        Files.writeString(source.resolve("pricing.phy"), """
                domain pricing;
                phy {
                    i18n { resources: "pricing-i18n"; defaultLocale: "en-US"; }
                    technical service invocationTrace {
                        implementation: "com.servpp.service.technical.InvocationTraceService";
                        config logger = "spp.spring.pricing";
                    }
                }
                """);
        Files.createDirectory(source.resolve("pricing-i18n"));
        Files.writeString(source.resolve("pricing-i18n/zh-CN.properties"), "QUOTED=费用：{amount} 美元。\n");
        Files.writeString(source.resolve("browse.spptest"), """
                domain catalogue;
                application storefront;
                test "Catalogue query returns only the matching row" scenario browse {
                    given Offer "inactive" { active = false }
                    given Offer "active" { active = true }
                    request { offers = []; criteria = { active = true } }
                    expect accepted;
                    expect reply.offers[0].offerId == "active";
                }
                test "Insert generates a missing business number and preserves a supplied number" scenario addOffer {
                    request { offer = { active = true }; registration = { confirmed = true } }
                    expect accepted;
                    expect reply.offer.offerId != null;
                    expect reply.offer.offerId != "";
                    request { offer = { offerId = "supplied"; active = true }; registration = { confirmed = true } }
                    expect accepted;
                    expect reply.offer.offerId == "supplied";
                }
                test "A conditional insert respects the preexisting participant and the APP header" scenario ensureOffer {
                    given Offer "existing" { active = true }
                    request { AppHeader = { globalSerialNumber = "fixed"; callMode = "LOCAL" };
                              offer = { offerId = "existing"; active = false }; registration = { confirmed = false } }
                    expect accepted;
                    expect reply.AppHeader.globalSerialNumber == "fixed";
                    expect reply.AppHeader.callMode == "REMOTE";
                    expect reply.offer.active == true;
                    request { offer = { offerId = "missing"; active = true }; registration = { confirmed = false } }
                    expect rejected UNCONFIRMED_OFFER;
                    request { offer = { offerId = "missing"; active = true }; registration = { confirmed = true } }
                    expect accepted;
                    expect reply.offer.offerId == "missing";
                }
                test "A read before the write transaction provides its revision" scenario reviseOffer {
                    given Offer "O-1" { active = true }
                    request { offer = { offerId = "O-1" }; revision = { active = false } }
                    expect accepted;
                    expect reply.offer.active == false;
                    expect Offer "O-1".active == false;
                }
                test "An APP local call uses the provider bean" scenario fetchRemotePrice {
                    request { remotePrice = { amount = 1.00 } }
                    expect accepted;
                    expect reply.remotePrice.fee == 0.14;
                }
                """);
        Files.writeString(source.resolve("preview.spptest"), """
                domain pricing;
                test "Prefab rounds a quotient and writes back its projected role" scenario preview {
                    request { quote = { reference = "Q-1"; amount = 1.00 } }
                    expect accepted;
                    expect reply.result.fee == 0.14;
                    expect reply.reference == "Q-1";
                    expect reply.label == "Fee: USD 0.14.";
                }
                test "The response uses the requested APP locale" scenario preview {
                    locale "zh-CN";
                    request { quote = { reference = "Q-2"; amount = 1.00 } }
                    expect accepted;
                    expect reply.label == "费用：0.14 美元。";
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("multidomain-app");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.storefront"});
        String mapper = Files.readString(output.resolve("src/main/resources/mappers/catalogue/OfferMapper.xml"));
        assertTrue(mapper.replaceAll("\\s+", " ").contains("WHERE r.\"ACTIVE\" = #{value0} ORDER BY r.\"OFFERID\""));
        Path catalogue = output.resolve("src/main/java/example/storefront/catalogue");
        assertTrue(Files.readString(catalogue.resolve("BrowseStartup.java"))
                .contains("service.browse(new ArrayList<>(), new SearchCriteria());"));
        assertTrue(Files.readString(catalogue.resolve("OfferStore.java"))
                .contains("participant.setOfferId(NumberService.assign(participant.getOfferId(), \"OFFER\"));"));
        String service = Files.readString(output.resolve("src/main/java/example/storefront/pricing/PreviewService.java"));
        Path pricing = output.resolve("src/main/java/example/storefront/pricing");
        String rules = Files.readString(pricing.resolve("BusinessRules.java"));
        assertTrue(rules.contains("Formulas.feeFor("));
        assertTrue(service.contains("quote.setFee(role0.getFee());"));
        assertTrue(service.contains("\"pricing.preview\","));
        assertTrue(service.contains("InvocationTrace.Hook(\"failure\", \"spp.spring.pricing\")"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void rejectsParallelScenariosWithoutPublishingOutput() throws Exception {
        Path source = temporary.newFolder("source").toPath();
        Files.writeString(source.resolve("example.spp"), """
                domain example;
                Role Input { int amount; }
                atomic calculate setAmount(Input) { input.amount = 1; }
                Scenario parallel settle(Input) { setAmount; }
                """);
        Path output = temporary.getRoot().toPath().resolve("emitted");
        var failure = assertThrows(CompilationException.class, () -> Main.run(new String[]{
                "build", "--target", "spring-mybatis", "--source", source.toString(), "--out", output.toString()}));
        assertEquals("SPRING_TARGET_UNSUPPORTED", failure.code());
        assertTrue(failure.getMessage().contains("scenario execution mode on settle"));
        assertFalse(Files.exists(output));
    }
}
