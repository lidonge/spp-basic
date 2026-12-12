package com.servpp.bankdepositdemo;

import org.junit.Test;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;
import static com.servpp.bankdepositdemo.BankDepositTransactionTest.*;

public class BankDepositStaleReversalTest {
    @Test(timeout=60000) public void interveningDepositInvalidatesPreparedReversalWithoutOverwritingIt() throws Exception { verify(false); }
    @Test(timeout=60000) public void changedOriginalReceiptInvalidatesPreparedReversal() throws Exception { verify(true); }
    private void verify(boolean changedReceipt) throws Exception {
        try (var demo=new BankDepositTestSupport()) {
            open(demo);var paid=demo.call("depositCash",deposit(100));
            Object request=demo.request("reverseCash",reversal(paid.path("cashDepositAgreement"),20261007,false));
            var gate=com.servpp.service.runtime.ExampleServiceBarrier.gate("bankdeposit.prepareCashReversalPostings");
            var worker=Executors.newSingleThreadExecutor();
            try {
                var attempt=worker.submit(()->demo.execute("reverseCash",request));
                assertTrue("Reversal reached its prepared boundary",gate.awaitReached(20_000));
                com.fasterxml.jackson.databind.JsonNode later=null;
                if (changedReceipt) changeStoredReceiptFee(demo,paid.path("cashDepositAgreement").path("depositNumber").asText(),1);
                else {
                    later=demo.call("depositCash",deposit(5));
                    assertEquals("SUCCEEDED",later.path("cashDepositAgreement").path("resultInfo").path("status").asText());
                }
                gate.release();
                boolean partial=changedReceipt && "testing".equals(System.getProperty("spp.environment"));
                com.fasterxml.jackson.databind.JsonNode response;
                if (partial) {
                    var error=assertThrows(ExecutionException.class,()->attempt.get(30,TimeUnit.SECONDS));
                    assertEquals("PERSISTENCE_VERSION_CONFLICT",error.getCause().getMessage());
                    response=demo.mapper.valueToTree(request);
                } else response=attempt.get(30,TimeUnit.SECONDS);
                var failed=response.path("cashReversalAgreement").path("resultInfo");
                assertEquals(failed.toString(),"FAILED",failed.path("status").asText());
                assertEquals(failed.toString(),!partial,failed.path("handled").asBoolean());
                if (partial) assertEquals("RECOVERY_REQUIRED",failed.path("failure").path("recoveryStatus").asText());
                amount(changedReceipt ? "100" : "105",demo.readAccounts().path("depositAccount").path("interestBase"));
                assertFalse(demo.call("readCashDeposit",Map.of("cashDepositAgreement",Map.of("depositNumber",paid.path("cashDepositAgreement").path("depositNumber").asText()))).path("cashDepositAgreement").path("reversed").asBoolean());
                if (changedReceipt) {
                    var original=demo.call("readCashDeposit",Map.of("cashDepositAgreement",Map.of("depositNumber",paid.path("cashDepositAgreement").path("depositNumber").asText())));
                    amount("1",original.path("cashDepositAgreement").path("fee"));
                    if (partial) {
                        assertEquals("RECONCILIATION_REQUIRED",response.path("cashFailureRecord").path("handlingState").asText());
                        return;
                    }
                    changeStoredReceiptFee(demo,paid.path("cashDepositAgreement").path("depositNumber").asText(),0);
                }
                var retried=demo.call("reverseCash",reversal(paid.path("cashDepositAgreement"),20261007,false));
                assertEquals("SUCCEEDED",retried.path("cashReversalAgreement").path("resultInfo").path("status").asText());
                amount(changedReceipt ? "0" : "5",retried.path("depositAccount").path("interestBase"));
                if (!changedReceipt) {
                var remaining=demo.call("readCashDeposit",Map.of("cashDepositAgreement",Map.of("depositNumber",later.path("cashDepositAgreement").path("depositNumber").asText())));
                assertEquals(8,remaining.path("depositPostingLines").size());
                }
            } finally { gate.close();worker.shutdownNow();assertTrue(worker.awaitTermination(5,TimeUnit.SECONDS)); }
        }
    }
    private void changeStoredReceiptFee(BankDepositTestSupport demo,String number,int fee) throws Exception {
        String url=System.getProperty("spp.bankdeposit.datasource-url");
        var store=new com.servpp.service.repository.JdbcObjectSnapshotStore(
            new com.servpp.service.jdbc.DriverManagerJdbcDataSource("org.h2.Driver",url,null,null),
            value->demo.mapper.valueToTree(value).toString(),"bankdeposit_cash_record");
        int changed=0;
        for (var row:store.findAll()) {
            if (!row.objectType().equals("CashDepositAgreement")) continue;
            var payload=(com.fasterxml.jackson.databind.node.ObjectNode)demo.mapper.readTree(row.payloadJson());
            if (!number.equals(payload.path("depositNumber").asText())) continue;
            payload.put("fee",fee);store.save(row.objectType(),row.objectId(),payload);changed++;
        }
        assertEquals(1,changed);
        try(var connection=java.sql.DriverManager.getConnection(url);var statement=connection.prepareStatement("UPDATE CASH_DEPOSITS SET fee=? WHERE depositNumber=?")) {
            statement.setInt(1,fee);statement.setString(2,number);assertEquals(1,statement.executeUpdate());
        }
    }

}
