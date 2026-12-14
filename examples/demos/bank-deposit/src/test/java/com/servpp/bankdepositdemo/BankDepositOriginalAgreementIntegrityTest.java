package com.servpp.bankdepositdemo;

import org.junit.Test;
import java.sql.DriverManager;
import java.util.Map;
import static org.junit.Assert.*;
import static com.servpp.bankdepositdemo.BankDepositTransactionTest.*;

public class BankDepositOriginalAgreementIntegrityTest {
    @Test public void missingOriginalIsNotTreatedAsACommittedDeposit() throws Exception { verify(0); }
    @Test public void storedUnbalancedOriginalIsRejectedBeforeReversal() throws Exception { verify(1); }
    @Test public void storedOriginalAccountChangeIsRejectedBeforeReversal() throws Exception { verify(2); }
    private void verify(int mode) throws Exception {
        try(var demo=new BankDepositTestSupport()) {
            open(demo);openSecondAccount(demo);var paid=demo.call("depositCash",deposit(100));
            String number=paid.path("cashDepositAgreement").path("depositNumber").asText();
            String url=System.getProperty("spp.bankdeposit.datasource-url");
            if(mode>0) {
                try(var connection=DriverManager.getConnection(url);var statement=connection.prepareStatement(mode==1 ? "UPDATE CASH_DEPOSITS SET amount=999 WHERE depositNumber=?" : "UPDATE CASH_DEPOSITS SET account_accountnumber='ACCOUNT-002' WHERE depositNumber=?")) {
                    statement.setString(1,number);assertEquals(1,statement.executeUpdate());
                }
            }
            var input=reversal(paid.path("cashDepositAgreement"),20261007,false);
            if(mode==0)input.put("cashDepositAgreement",Map.of("depositNumber","NONEXISTENT"));
            String expected=mode==0 ? "PARTICIPANT_NOT_IDENTIFIED" : mode==1 ? "ORIGINAL_DEPOSIT_MOVEMENT_NOT_BALANCED" : "ORIGINAL_DEPOSIT_ACCOUNT_MISMATCH";
            assertEquals(expected,assertThrows(IllegalStateException.class,()->demo.call("reverseCash",input)).getMessage());
            amount("100",demo.readAccounts().path("depositAccount").path("interestBase"));
            amount("0",demo.readAccounts("ACCOUNT-002", "CASH-002").path("depositAccount").path("interestBase"));
            amount("-100",demo.readAccounts().path("cashSettlementAccount").path("balance"));
            try(var connection=DriverManager.getConnection(url);var statement=connection.createStatement()) {
                for(String table:new String[]{"CASH_REVERSALS","CASH_REVERSAL_POSTINGS"})try(var rows=statement.executeQuery("SELECT COUNT(*) FROM "+table)) {
                    assertTrue(rows.next());assertEquals(0,rows.getInt(1));
                }
            }
        }
    }
}
