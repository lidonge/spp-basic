package example.client.transfercase;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Set;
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
        assertEquals("9.00", reply.at("/payment/amount").asText());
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
        var request = definition.at("/components/schemas/SubmitPaymentRequest");
        assertEquals(Set.of("credit", "payment"), names(request.path("required")));
        var credit = definition.at(request.at("/properties/credit/$ref").asText().substring(1));
        assertEquals("Destination account number", credit.at("/properties/accountId/description").asText());
        assertEquals(Set.of("accountId"), names(credit.path("required")));
        var payment = definition.at(request.at("/properties/payment/$ref").asText().substring(1));
        assertEquals(Set.of("amount"), names(payment.path("required")));
        var response = definition.at("/components/schemas/SubmitPaymentResponse/properties");
        var roles = new java.util.HashSet<String>();
        response.fieldNames().forEachRemaining(roles::add);
        assertEquals(Set.of("debit", "credit", "payment"), roles);
        for (String account : Set.of("debit", "credit")) {
            var record = definition.at(response.at("/" + account + "/$ref").asText().substring(1));
            assertTrue(record.at("/properties/accountId").isObject());
        }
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
        var previewRequest = definition.at("/components/schemas/PreviewPaymentRequest/properties/payment/$ref");
        assertEquals(Set.of("gross"), names(definition.at(previewRequest.asText().substring(1)).path("required")));
        assertFalse(definition.path("paths").has("/api/transfercase.submitPayment"));
        assertEquals(302, http.perform(get("/swagger-ui.html")).andReturn().getResponse().getStatus());
    }

    private static Set<String> names(com.fasterxml.jackson.databind.JsonNode array) {
        var values = new java.util.HashSet<String>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }
}
