package com.servpp.bankdepositdemo;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class BankDepositConcurrencyTest {
    @Test(timeout=60000) public void concurrentSameAccountRejectsStaleFactsAndAllowsFreshRetry() throws Exception {
        try (var demo = new BankDepositTestSupport()) {
            BankDepositTransactionTest.open(demo);
            Object firstRequest = demo.request("depositCash", BankDepositTransactionTest.deposit(100));
            Object secondRequest = demo.request("depositCash", BankDepositTransactionTest.deposit(200));
            var executor = Executors.newFixedThreadPool(2);
            com.fasterxml.jackson.databind.JsonNode first, second;
            try (var barrier = com.servpp.service.runtime.ExampleServiceBarrier.activate("bankdeposit.prepareDepositAgreement", 2)) {
                var one = executor.submit(() -> demo.execute("depositCash", firstRequest));
                var two = executor.submit(() -> demo.execute("depositCash", secondRequest));
                first = one.get(40, TimeUnit.SECONDS); second = two.get(40, TimeUnit.SECONDS);
                barrier.verifyReached();
            } finally { executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)); }
            boolean firstWon = "SUCCEEDED".equals(first.path("cashDepositAgreement").path("resultInfo").path("status").asText());
            var winner = firstWon ? first : second;
            var loser = firstWon ? second : first;
            assertEquals(winner.toString(), "SUCCEEDED", winner.path("cashDepositAgreement").path("resultInfo").path("status").asText());
            var failure = loser.path("cashDepositAgreement").path("resultInfo");
            assertEquals(loser.toString(), "FAILED", failure.path("status").asText());
            assertTrue(failure.toString(), failure.path("handled").asBoolean());
            String committed = firstWon ? "100" : "200";
            BankDepositTransactionTest.amount(committed, demo.readAccounts().path("depositAccount").path("interestBase"));
            BankDepositTransactionTest.amount("-" + committed, demo.readAccounts().path("cashSettlementAccount").path("balance"));
            var facts = demo.readAccounts();
            assertEquals(1, facts.path("accountEligibility").path("detailCount").asInt());
            BankDepositTransactionTest.amount(committed, facts.path("accountEligibility").path("accountBalance"));
            var retried = demo.call("depositCash", BankDepositTransactionTest.deposit(firstWon ? 200 : 100));
            assertEquals(retried.toString(), "SUCCEEDED", retried.path("cashDepositAgreement").path("resultInfo").path("status").asText());
            BankDepositTransactionTest.amount("300", retried.path("depositAccount").path("interestBase"));
            assertEquals(2, retried.path("accountEligibility").path("detailCount").asInt());
        }
    }
    @Test(timeout=60000) public void concurrentReversalsCannotRemoveOriginalFundsTwice() throws Exception {
        try (var demo = new BankDepositTestSupport()) {
            BankDepositTransactionTest.open(demo); var paid = demo.call("depositCash",BankDepositTransactionTest.deposit(100));
            var input = BankDepositTransactionTest.reversal(paid.path("cashDepositAgreement"),20261007,false);
            Object firstRequest = demo.request("reverseCash",input); Object secondRequest = demo.request("reverseCash",input);
            var executor = Executors.newFixedThreadPool(2);
            try (var barrier = com.servpp.service.runtime.ExampleServiceBarrier.activate("bankdeposit.prepareCashReversalPostings",2)) {
                var firstFuture = executor.submit(() -> demo.execute("reverseCash",firstRequest));
                var secondFuture = executor.submit(() -> demo.execute("reverseCash",secondRequest));
                var first = firstFuture.get(40,TimeUnit.SECONDS); var second = secondFuture.get(40,TimeUnit.SECONDS);
                barrier.verifyReached();
                var firstInfo = first.path("cashReversalAgreement").path("resultInfo");
                var secondInfo = second.path("cashReversalAgreement").path("resultInfo");
                assertEquals(1,(firstInfo.path("status").asText().equals("SUCCEEDED")?1:0)+(secondInfo.path("status").asText().equals("SUCCEEDED")?1:0));
                var failed = firstInfo.path("status").asText().equals("FAILED") ? firstInfo : secondInfo;
                assertEquals("FAILED",failed.path("status").asText());
                assertEquals("ROLLED_BACK",failed.path("failure").path("recoveryStatus").asText());
                assertTrue(failed.path("handled").asBoolean());
                var winner = firstInfo.path("status").asText().equals("SUCCEEDED") ? first : second;
                var saved = demo.call("readCashReversal",Map.of("cashReversalAgreement",Map.of("reversalNumber",winner.path("cashReversalAgreement").path("reversalNumber").asText())));
                assertEquals(8,saved.path("cashReversalPostingLines").size());
            } finally { executor.shutdownNow(); assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS)); }
            var account = demo.readAccounts();
            var cash = demo.readAccounts();
            BankDepositTransactionTest.amount("0",account.path("depositAccount").path("interestBase"));
            BankDepositTransactionTest.amount("0",cash.path("cashSettlementAccount").path("balance"));
        }
    }
    @Test(timeout=60000) public void concurrentIndependentAccountsKeepFundsAndRecordsSeparate() throws Exception {
        // Customer accounts differ, but both postings legitimately lock shared bank income accounts.
        try (var demo = new BankDepositTestSupport(10000)) {
            BankDepositTransactionTest.open(demo); BankDepositTransactionTest.openSecondAccount(demo);
            var second = BankDepositTransactionTest.deposit(200);
            second.put("depositAccount",Map.of("accountNumber","ACCOUNT-002"));
            second.put("accountEligibility",Map.of("accountNumber","ACCOUNT-002"));
            second.put("depositAccrualState",Map.of("accountNumber","ACCOUNT-002"));
            second.put("cashSettlementAccount",Map.of("accountNumber","CASH-002"));
            Object firstRequest = demo.request("depositCash",BankDepositTransactionTest.deposit(100));
            Object secondRequest = demo.request("depositCash",second);
            var executor = Executors.newFixedThreadPool(2);
            try (var barrier = com.servpp.service.runtime.ExampleServiceBarrier.activate("bankdeposit.prepareDepositAgreement",2)) {
                var firstFuture = executor.submit(() -> demo.execute("depositCash",firstRequest));
                var secondFuture = executor.submit(() -> demo.execute("depositCash",secondRequest));
                var first = firstFuture.get(40,TimeUnit.SECONDS); var other = secondFuture.get(40,TimeUnit.SECONDS);
                barrier.verifyReached();
                assertEquals(first.toString(),"SUCCEEDED",first.path("cashDepositAgreement").path("resultInfo").path("status").asText());
                assertEquals(other.toString(),"SUCCEEDED",other.path("cashDepositAgreement").path("resultInfo").path("status").asText());
                assertNotEquals(first.path("cashDepositAgreement").path("depositNumber"),other.path("cashDepositAgreement").path("depositNumber"));
                assertEquals("ACCOUNT-001",first.path("cashDepositAgreement").path("account").path("accountNumber").asText());
                assertEquals("ACCOUNT-002",other.path("cashDepositAgreement").path("account").path("accountNumber").asText());
            } finally { executor.shutdownNow(); assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS)); }
            var one = demo.readAccounts();
            var two = demo.readAccounts("ACCOUNT-002", "CASH-002");
            BankDepositTransactionTest.amount("100",one.path("depositAccount").path("interestBase"));
            BankDepositTransactionTest.amount("200",two.path("depositAccount").path("interestBase"));
            var cashOne = demo.readAccounts();
            var cashTwo = demo.readAccounts("ACCOUNT-002", "CASH-002");
            BankDepositTransactionTest.amount("-100",cashOne.path("cashSettlementAccount").path("balance"));
            BankDepositTransactionTest.amount("-200",cashTwo.path("cashSettlementAccount").path("balance"));
            for (String account : new String[]{"ACCOUNT-001","ACCOUNT-002"}) {
                var facts = demo.readAccounts(account, "CASH-001");
                assertEquals(1,facts.path("accountEligibility").path("detailCount").asInt());
            }
        }
    }
}
