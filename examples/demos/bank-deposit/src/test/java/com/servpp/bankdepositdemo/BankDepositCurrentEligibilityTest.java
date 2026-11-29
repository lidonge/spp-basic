package com.servpp.bankdepositdemo;

import org.junit.Test;
import java.sql.DriverManager;
import java.util.Map;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import static org.junit.Assert.*;
import static com.servpp.bankdepositdemo.BankDepositTransactionTest.*;

public class BankDepositCurrentEligibilityTest {
    @Test public void currentFrozenStatusOverridesCallerAndOriginalActiveFacts() throws Exception {
        try (var demo=new BankDepositTestSupport()) {
            open(demo);var paid=demo.call("depositCash",deposit(100));
            String url=System.getProperty("spp.bankdeposit.datasource-url");
            var snapshots=new JdbcObjectSnapshotStore(new DriverManagerJdbcDataSource("org.h2.Driver",url,null,null),
                    value->demo.mapper.valueToTree(value).toString(),"bankdeposit_cash_record");
            int changed=0;
            for (var row:snapshots.findAll()) if (row.objectType().equals("AccountEligibility")) {
                var payload=(ObjectNode)demo.mapper.readTree(row.payloadJson());
                if (payload.path("accountNumber").asText().equals("ACCOUNT-001")) {
                    payload.put("status","FROZEN");snapshots.save(row.objectType(),row.objectId(),payload);changed++;
                }
            }
            assertEquals(1,changed);
            try(var connection=DriverManager.getConnection(url);var statement=connection.createStatement()) {
                assertEquals(1,statement.executeUpdate("UPDATE ACCOUNT_ELIGIBILITY SET status='FROZEN' WHERE accountNumber='ACCOUNT-001'"));
            }
            var input=reversal(paid.path("cashDepositAgreement"),20261007,false);
            input.put("accountEligibility",Map.of("accountNumber","ACCOUNT-001","status","ACTIVE"));
            assertEquals("EN111",assertThrows(IllegalStateException.class,()->demo.call("reverseCash",input)).getMessage());
            // SA01116 remains a core-rule exception, not an admitted cash reversal path.
            input.put("depositOperatorFacts",Map.of("operationCode","1102","transactionPrefix","SA01116"));
            assertEquals("UNSUPPORTED_CASH_REVERSAL_PATH",assertThrows(IllegalStateException.class,()->demo.call("reverseCash",input)).getMessage());
            amount("100",demo.readAccounts().path("depositAccount").path("interestBase"));
            assertEquals("FROZEN",demo.readAccounts().path("accountEligibility").path("status").asText());
            assertFalse(demo.call("readCashDeposit",Map.of("cashDepositAgreement",Map.of("depositNumber",paid.path("cashDepositAgreement").path("depositNumber").asText()))).path("cashDepositAgreement").path("reversed").asBoolean());
            try(var connection=DriverManager.getConnection(url);var statement=connection.createStatement();var rows=statement.executeQuery("SELECT COUNT(*) FROM CASH_REVERSALS")) {
                assertTrue(rows.next());assertEquals(0,rows.getInt(1));
            }
        }
    }
}
