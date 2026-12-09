package example.client.transfercase;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = "spp.web.envelope-enabled=true")
@AutoConfigureMockMvc
@DirtiesContext
class TransferWireFormatTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;

    @Test
    void rejectedTransfersUseTheNativeJdbcBalanceScale() throws Exception {
        db.update("INSERT INTO \"SOURCE_ACCOUNTS\" VALUES ('D1', 12.50)");
        db.update("INSERT INTO \"DESTINATION_ACCOUNTS\" VALUES ('C1', 90.00)");
        for (String amount : new String[]{"13.00", "11.00"}) {
            var response = http.perform(post("/api/transfercase.submitPayment").contentType("application/json")
                    .content("""
                            {"debit":{"accountId":"D1"},"credit":{"accountId":"C1"},"payment":{"amount":%s}}
                            """.formatted(amount))).andReturn().getResponse();
            assertEquals(400, response.getStatus());
            var reply = json.readTree(response.getContentAsString());
            assertEquals("QUANTUM_BOUND_REJECTED", reply.path("error").asText());
            assertEquals(new BigDecimal("12.500000000000"), reply.at("/participants/debit/balance").decimalValue());
            assertEquals(new BigDecimal("90.000000000000"), reply.at("/participants/credit/balance").decimalValue());
        }
    }
}
