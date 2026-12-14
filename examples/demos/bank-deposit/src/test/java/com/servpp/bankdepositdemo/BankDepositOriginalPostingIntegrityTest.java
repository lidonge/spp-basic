package com.servpp.bankdepositdemo;

import org.junit.Test;
import java.sql.DriverManager;
import java.util.Map;
import static org.junit.Assert.*;
import static com.servpp.bankdepositdemo.BankDepositTransactionTest.*;

public class BankDepositOriginalPostingIntegrityTest {
    @Test public void changedOriginalPostingAmountPreventsReversal() throws Exception { verify(false, false); }
    @Test public void missingOriginalPostingPreventsReversal() throws Exception { verify(true, false); }
    @Test public void changedOriginalPostingSubjectPreventsReversal() throws Exception { verify(false, true); }
    private void verify(boolean missing, boolean subject) throws Exception {
        try (var demo = new BankDepositTestSupport()) {
            open(demo);
            var paid = demo.call("depositCash", deposit(100));
            String number = paid.path("cashDepositAgreement").path("depositNumber").asText();
            String url = System.getProperty("spp.bankdeposit.datasource-url");
            // Deliberately damage the stored fixture in the mapped table.
            String damage = missing ? "DELETE FROM CASH_POSTINGS"
                    : subject ? "UPDATE CASH_POSTINGS SET subject = 'WRONG_SUBJECT', spp_version = spp_version + 1"
                    : "UPDATE CASH_POSTINGS SET amount = 999, spp_version = spp_version + 1";
            try (var connection = DriverManager.getConnection(url);
                 var statement = connection.prepareStatement(damage + " WHERE deposit_depositnumber = ? AND slot = 1")) {
                statement.setString(1, number);
                assertEquals(1, statement.executeUpdate());
            }
            var stored = demo.call("readCashDeposit", Map.of("cashDepositAgreement", Map.of("depositNumber", number)));
            assertEquals(missing ? 7 : 8, stored.path("depositPostingLines").size());
            var failure = assertThrows(IllegalStateException.class,
                    () -> demo.call("reverseCash", reversal(paid.path("cashDepositAgreement"), 20261007, false)));
            assertEquals(missing ? "INVALID_ORIGINAL_DEPOSIT_POSTINGS" : "ORIGINAL_DEPOSIT_LEDGER_EVIDENCE_MISMATCH", failure.getMessage());
            amount("100", demo.readAccounts().path("depositAccount").path("interestBase"));
            amount("-100", demo.readAccounts().path("cashSettlementAccount").path("balance"));
            assertFalse(demo.call("readCashDeposit", Map.of("cashDepositAgreement",
                    Map.of("depositNumber", number))).path("cashDepositAgreement").path("reversed").asBoolean());
            try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT COUNT(*) FROM CASH_REVERSAL_POSTINGS")) {
                assertTrue(rows.next()); assertEquals(0, rows.getInt(1));
            }
        }
    }
}
