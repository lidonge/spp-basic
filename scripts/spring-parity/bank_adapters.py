"""Swap native test-only boundaries for the corresponding Spring boundaries."""
import re


def replace_range(source, first, last, replacement='', offset=0):
    start = source.index(first, offset)
    end = source.index(last, start)
    return source[:start] + replacement + source[end:]


def adapt(name, text):
    text = re.sub(r'^import com\.servpp\.service\.(?:runtime\.Example\w+|jdbc\.DriverManagerJdbcDataSource|repository\.JdbcObjectSnapshotStore|transaction\.JdbcQuantumJournalStore);\n',
                  '', text, flags=re.M)
    text = text.replace('DriverManager.getConnection(url)', 'demo.connection()')
    text = text.replace('java.sql.demo.connection()', 'demo.connection()')
    text = text.replace('ExampleServiceFaults.activate', 'SpringFaults.activate').replace('ExampleJdbcFaults.activate', 'SpringFaults.activate')
    text = text.replace('com.servpp.service.runtime.ExampleServiceBarrier.activate', 'SpringFaults.barrier')
    text = text.replace('com.servpp.service.idempotency.BusinessIdempotencyManager.wasReplay()', 'BankDepositTestSupport.wasReplay()')

    match name:
        case 'BankDepositAgreementReuseTest':
            return replace_range(text, '            for (String name', '            var result', '''            var state = (com.fasterxml.jackson.databind.node.ObjectNode) request;
            state.withObject("/normal").put("amount", new BigDecimal("500"));
            state.withObject("/overlap").put("amount", new BigDecimal("500"));
            state.withObject("/agreementPolicy").put("mode", "2").put("currency", "CNY");
''')
        case 'BankDepositPostingRulesTest':
            return replace_range(text, '                    var participants', '                }', '''                    ((com.fasterxml.jackson.databind.node.ObjectNode)
                            ((com.fasterxml.jackson.databind.JsonNode) request).path("depositPostingLines").get(0)).putNull("subject");
''')
        case 'BankDepositIdempotencyTest':
            text = replace_range(text, '        Object request = demo.request(service,input);', '    @Test', '''        return demo.remote(service, input, caller, serial);
    }
''')
            return text.replace('com.servpp.service.idempotency.BusinessIdempotencyManager.isAvailable()', 'true')
        case 'BankDepositCommitOutcomeTest':
            text = text.replace('org.junit.Assume.assumeFalse', 'org.junit.jupiter.api.Assumptions.assumeFalse'
                                ).replace('assumeFalse("This verifies the single-schema LOCAL boundary", "testing".equals(System.getProperty("spp.environment")));',
                                          'assumeFalse("testing".equals(System.getProperty("spp.environment")), "This verifies the single-schema LOCAL boundary");')
            return text.replace('else assertThrows(IllegalStateException.class,()->demo.execute(scene,request));',
                                'else assertThrows(points[i], IllegalStateException.class,()->demo.execute(scene,request));')
        case 'BankDepositHttpTest':
            return http_case(text)
        case 'BankDepositOriginalAgreementIntegrityTest':
            return replace_range(text, '                var store=', '                try(var connection')
        case 'BankDepositOriginalPostingIntegrityTest':
            text = replace_range(text, '            var snapshots', '            var stored')
            return text.replace('the stored fixture in both persistence representations', 'the stored Spring posting')
        case 'BankDepositCurrentEligibilityTest':
            return replace_range(text, '            var snapshots=', '            try(var connection')
        case 'BankDepositStaleReversalTest':
            if '            var gate=com.servpp.service.runtime.ExampleServiceBarrier.gate(' in text:
                # NGR S8: the demo test uses the generated barrier probe; the Spring target keeps its latch + SpringFaults gate.
                text = text.replace('            var gate=com.servpp.service.runtime.ExampleServiceBarrier.gate(',
                                    '            var prepared=new CountDownLatch(1);var resume=new CountDownLatch(1);\n            var services=', 1)
                text = (text.replace('gate.awaitReached(20_000)', 'prepared.await(20,TimeUnit.SECONDS)')
                        .replace('gate.release();', 'resume.countDown();').replace('gate.close();', 'resume.countDown();'))
            text = replace_range(text, '            var services=', '                var attempt=', '''            var worker = Executors.newSingleThreadExecutor();
            try (var gate = SpringFaults.gate("bankdeposit.prepareCashReversalPostings", prepared, resume)) {
''')
            return replace_range(text, '        var store=', '        try(var connection')
        case 'BankDepositFailureDispositionTest':
            text = replace_range(text, '    public static class RejectFailureRecord', '    @Test')
            text = replace_range(text, '            RejectFailureRecord.attempts', '            String scene=',
                                 '            var attempts = new java.util.concurrent.atomic.AtomicInteger();\n')
            return text.replace('try (var fault=', 'try (var disposition = SpringFaults.dispositionFault(attempts); var fault='
                                ).replace('RejectFailureRecord.attempts.get()', 'attempts.get()')
        case 'BankDepositPartialPostingTest':
            return partial_posting_case(text)
        case 'BankDepositRepaymentTest':
            return repayment_case(text)
        case 'BankDepositRestartTest':
            return text.replace('    @Rule public TemporaryFolder temporary = new TemporaryFolder();',
                                '    @org.junit.jupiter.api.io.TempDir Path temporary;'
                                ).replace('temporary.newFolder("restart").toPath()', 'Files.createTempDirectory(temporary, "restart")'
                                ).replace('"jdbc:h2:file:"+root.resolve("records")+";DB_CLOSE_DELAY=-1;WRITE_DELAY=0"',
                                          'BankDepositTestSupport.restartUrl(root.resolve("records"))')
    return text


def http_case(text):
    text = text.replace('new BankDepositTestSupport()', 'new BankDepositTestSupport(true)')
    # NGR S7b: the test builds the generated <App>Application (was: a web.properties catalog); both start the region.
    start = '            var application' if '            var application' in text else '            Properties catalog'
    text = replace_range(text, start, '                var client',
                         '            boolean coordinated = true;\n')
    text = text[:text.index('            } finally')] + '        }\n    }\n}\n'
    text = text.replace('server.port()', 'demo.port()')
    text = text.replace('.POST(HttpRequest.BodyPublishers.ofString(demo.mapper',
                        '.header("Content-Type", "application/json")\n                        .POST(HttpRequest.BodyPublishers.ofString(demo.mapper')
    return text.replace('var replay = client.send(request,HttpResponse.BodyHandlers.ofString());', '''
                var replay = client.send(HttpRequest.newBuilder(depositUrl).timeout(Duration.ofSeconds(30))
                        .header("Cookie", cookie).header("X-SPP-Request-Serial", "HTTP-DEPOSIT-AGAIN")
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                        HttpResponse.BodyHandlers.ofString());''')


def partial_posting_case(text):
    text = replace_range(text, '    public static class FourthInsertFault', '    @Test', '''    private int count(BankDepositTestSupport demo, String table) throws Exception {
        try (var connection = demo.connection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }
''')
    text = text.replace('            arm(table);\n', '')
    text = replace_range(text, '            if (split) assertThrows', '            var failed', '''            try (var fault = SpringFaults.activate(reversing ? "bankdeposit.insertCashReversalPostingLine"
                    : "bankdeposit.insertDepositPostingLine", "after", 4)) {
                if (split) assertThrows(IllegalStateException.class, () -> demo.execute(service, request));
                else demo.execute(service, request);
                fault.verifyTriggered();
                assertEquals("Failure must occur on the fourth row write", 4, fault.hits());
            }
''')
    text = text.replace('count(table)', 'count(demo, table)').replace('count("CASH_POSTINGS")', 'count(demo, "CASH_POSTINGS")')
    return replace_range(text, '                try (var connection = connect()', '                var retried')


def repayment_case(text):
    text = replace_range(text, '    private JdbcQuantumJournalStore ledger()', '    @Test')
    text = text.replace('assertConserved()', 'assertConserved(demo)')
    text = text.replace('private void assertConserved(demo)', 'private void assertConserved(BankDepositTestSupport demo) throws Exception')
    start = text.index('        var totals =')
    end = text.index('    }\n', text.index('        totals.forEach', start))
    text = text[:start] + '''        try (var connection = demo.connection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT SUM(position) FROM ("
                     + "SELECT INTERESTBASE + OVERDRAFTINTEREST + COLLECTIONINTEREST + OVERDRAFTPRINCIPAL AS position FROM DEPOSIT_ACCOUNTS"
                     + " UNION ALL SELECT BALANCE FROM CASH_SETTLEMENT_ACCOUNTS"
                     + " UNION ALL SELECT BALANCE FROM INTEREST_INCOME_ACCOUNTS"
                     + " UNION ALL SELECT BALANCE FROM COLLECTION_INCOME_ACCOUNTS"
                     + " UNION ALL SELECT BALANCE FROM PRINCIPAL_RECOVERY_ACCOUNTS) bank_positions")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getBigDecimal(1).signum());
        }
''' + text[end:]
    text = replace_range(text, '            var store = ledger();', '            var input =', '''            try (var connection = demo.connection(); var statement = connection.createStatement()) {
                assertEquals(1, statement.executeUpdate("UPDATE INTEREST_INCOME_ACCOUNTS SET BALANCE=0 WHERE ACCOUNTNUMBER='BANK-INTEREST'"));
            }
''')
    return replace_range(text, '            var snapshots =', '            demo.call("registerFeeSchedule"')
