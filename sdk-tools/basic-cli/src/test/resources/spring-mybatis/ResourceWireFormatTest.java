package example.client.transfercase;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
class ResourceWireFormatTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;

    @Test
    void exposesBusinessRecordsAndProblemsWithoutTheEnvelope() throws Exception {
        var preview = http.perform(get("/transfercase/preview-payment").param("gross", "10.00"))
                .andReturn().getResponse();
        assertEquals(200, preview.getStatus());
        var reply = json.readTree(preview.getContentAsString());
        assertEquals("9.00", reply.get("amount").asText());
        assertFalse(reply.has("participants"));

        var failure = http.perform(post("/debit-accounts/D1/submit-payment")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"credit":{"accountId":"C1"},"payment":{"amount":5.00}}
                        """)).andReturn().getResponse();
        assertTrue(failure.getStatus() >= 400 && failure.getStatus() < 500);
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON_VALUE, failure.getContentType());
        assertTrue(json.readTree(failure.getContentAsString()).hasNonNull("code"));

        var envelope = http.perform(post("/api/transfercase.submitPayment")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse();
        assertEquals(404, envelope.getStatus());

        var api = http.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertEquals(200, api.getStatus());
        var definition = json.readTree(api.getContentAsString());
        assertFalse(definition.at("/paths/~1debit-accounts~1{accountId}~1submit-payment/post").isMissingNode());
        var request = definition.at("/components/schemas/SubmitPaymentRequest/properties");
        assertFalse(request.has("amount"));
        assertTrue(request.has("credit"));
        assertTrue(request.has("payment"));
        var credit = definition.at(request.at("/credit/$ref").asText().substring(1));
        assertEquals("Destination account number", credit.at("/properties/accountId/description").asText());
        assertTrue(credit.path("required").toString().contains("accountId"));
        var read = definition.at("/paths/~1transfercase~1preview-payment");
        assertFalse(read.has("get"));
        assertTrue(read.path("post").has("requestBody"));
        assertEquals("transfercase", read.at("/post/tags/0").asText());
        assertTrue(read.at("/post/responses/400/content").has("application/problem+json"));
        var nested = http.perform(post("/transfercase/preview-payment").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"payment":{"gross":10.00}}
                        """)).andReturn().getResponse();
        assertEquals(200, nested.getStatus());
        assertEquals(reply, json.readTree(nested.getContentAsString()));
        assertTrue(definition.at("/components/schemas/PreviewPaymentResponse/properties").has("amount"));
        assertFalse(definition.path("paths").has("/api/transfercase.submitPayment"));
        assertEquals(302, http.perform(get("/swagger-ui.html")).andReturn().getResponse().getStatus());
    }
}
