package com.servpp.generated.netting;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

@SpringBootTest(properties = "spp.web.envelope-enabled=true")
@AutoConfigureMockMvc
@DirtiesContext
class SettlementReplySpringTest {
    @Autowired MockMvc http;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired ConfigurableTransactionManager transactions;

    @Test void failureAfterTheReceiptCommitsDoesNotInviteAnotherPayment() throws Exception {
        db.update("INSERT INTO LEDGER_ACCOUNTS VALUES ('from',20), ('via',0), ('to',0)");
        transactions.addListener(new TransactionExecutionListener() {
            private int commits;
            @Override public void afterCommit(TransactionExecution tx, Throwable failure) {
                // The settlement commits first, then the coordinator commits the reply.
                if (failure == null && ++commits == 2) throw new IllegalStateException("private receipt detail");
            }
        });
        var payment = post("/api/netting.payThroughTransit").principal(() -> "client")
                .header("X-SPP-Request-Serial", "payment-1").contentType("application/json").content("""
                    {"source":{"accountCode":"from"},"transit":{"accountCode":"via"},
                     "destination":{"accountCode":"to"},"payment":{"reference":"invoice","amount":7}}
                    """);
        var first = http.perform(payment).andReturn().getResponse();
        var retry = http.perform(payment).andReturn().getResponse();
        assertEquals(200, retry.getStatus(), retry.getContentAsString());
        var result = json.readTree(retry.getContentAsString());
        assertTrue(result.path("replayed").asBoolean());
        assertEquals(13, result.at("/participants/source/balance").asDouble());
        assertEquals(7, result.at("/participants/destination/balance").asDouble());
        assertEquals(List.of(13, 7, 0), db.queryForList("SELECT BALANCE FROM LEDGER_ACCOUNTS ORDER BY ACCOUNTCODE", Integer.class));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM SPP_TRANSFER_JOURNAL", Integer.class));
        assertEquals(503, first.getStatus(), first.getContentAsString());
        var error = json.readTree(first.getContentAsString());
        assertEquals("SPP_OUTCOME_UNKNOWN", error.path("error").asText());
        assertEquals("same-request-key", error.path("retry").asText());
        assertFalse(first.getContentAsString().contains("private receipt detail"));
    }
}
