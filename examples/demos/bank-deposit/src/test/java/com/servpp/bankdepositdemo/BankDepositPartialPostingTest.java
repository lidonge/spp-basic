package com.servpp.bankdepositdemo;

import org.junit.Test;
import org.h2.api.Trigger;
import java.sql.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static com.servpp.bankdepositdemo.BankDepositTransactionTest.*;

/** Technical storage fault only; all business work runs through generated scenarios. */
public class BankDepositPartialPostingTest {
    public static class FourthInsertFault implements Trigger {
        static final AtomicInteger writes = new AtomicInteger();
        @Override public void fire(Connection connection, Object[] oldRow, Object[] newRow) throws SQLException {
            if (writes.incrementAndGet() == 4) throw new SQLException("TEST_FOURTH_POSTING_WRITE", "45000");
        }
    }
    private Connection connect() throws SQLException {
        return DriverManager.getConnection(System.getProperty("spp.bankdeposit.datasource-url"));
    }
    private void arm(String table) throws Exception {
        FourthInsertFault.writes.set(0);
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER FAIL_FOURTH AFTER INSERT ON " + table
                    + " FOR EACH ROW CALL 'com.servpp.bankdepositdemo.BankDepositPartialPostingTest$FourthInsertFault'");
        }
    }
    private int count(String table) throws Exception {
        try (var connection = connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertTrue(rows.next()); return rows.getInt(1);
        }
    }
    @Test public void partialDepositPostingFailureRestoresMoney() throws Exception { verify(false); }
    @Test public void partialReversalPostingFailureRestoresMoney() throws Exception { verify(true); }
    private void verify(boolean reversing) throws Exception {
        try (var demo = new BankDepositTestSupport()) {
            open(demo);
            var paid = reversing ? demo.call("depositCash", deposit(100)) : null;
            String table = reversing ? "CASH_REVERSAL_POSTINGS" : "CASH_POSTINGS";
            arm(table);
            String service = reversing ? "reverseCash" : "depositCash";
            Object request = demo.request(service, reversing
                    ? reversal(paid.path("cashDepositAgreement"), 20261007, false) : deposit(100));
            boolean split = "testing".equals(System.getProperty("spp.environment"));
            if (split) assertThrows(IllegalStateException.class, () -> demo.execute(service, request));
            else demo.execute(service, request);
            assertEquals("Failure must occur after three successful row writes", 4, FourthInsertFault.writes.get());
            var failed = demo.mapper.valueToTree(request);
            var info = failed.path(reversing ? "cashReversalAgreement" : "cashDepositAgreement").path("resultInfo");
            assertEquals("FAILED", info.path("status").asText());
            assertEquals(split ? "RECOVERY_REQUIRED" : "ROLLED_BACK", info.path("failure").path("recoveryStatus").asText());
            assertEquals(0, count(table));
            amount(reversing ? "100" : "0", demo.readAccounts().path("depositAccount").path("interestBase"));
            amount(reversing ? "-100" : "0", demo.readAccounts().path("cashSettlementAccount").path("balance"));
            if (reversing) {
                var original = demo.call("readCashDeposit", Map.of("cashDepositAgreement",
                        Map.of("depositNumber", paid.path("cashDepositAgreement").path("depositNumber").asText())));
                assertEquals(split, original.path("cashDepositAgreement").path("reversed").asBoolean());
                assertEquals(8, count("CASH_POSTINGS"));
            }
            if (!split) {
                try (var connection = connect(); var statement = connection.createStatement()) {
                    statement.execute("DROP TRIGGER FAIL_FOURTH");
                }
                var retried = demo.call(service, reversing
                        ? reversal(paid.path("cashDepositAgreement"), 20261007, false) : deposit(100));
                assertEquals("SUCCEEDED", retried.path(reversing ? "cashReversalAgreement" : "cashDepositAgreement")
                        .path("resultInfo").path("status").asText());
                assertEquals(8, count(table));
                amount(reversing ? "0" : "100", retried.path("depositAccount").path("interestBase"));
            }
        }
    }
}
