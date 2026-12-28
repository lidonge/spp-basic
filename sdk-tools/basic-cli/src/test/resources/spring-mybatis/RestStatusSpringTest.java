package com.servpp.generated.limits;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Status of a business rejection the APP does not map, on the derived resource route (POST /rows) and on the APP route
 * (POST /limits/place). FALLBACK is 0 for no domain fallback, else the fallback the fixture declares (the test copy
 * replaces it). ACCOUNT_FROZEN is declared 403 in both fixtures.
 */
@SpringBootTest(properties = "spp.web.envelope-enabled=true")
@AutoConfigureMockMvc
class RestStatusSpringTest {
    static final int FALLBACK = 0;
    static final StringBuilder MATRIX = new StringBuilder();
    @Autowired MockMvc http;

    @org.junit.jupiter.api.AfterAll static void print() { System.out.print(MATRIX); }

    private final ObjectMapper json = new ObjectMapper();
    private int serial;

    private org.springframework.mock.web.MockHttpServletResponse send(String path, String body) throws Exception {
        return http.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
    }

    private void cell(String route, String mode, int expected) throws Exception {
        String code = "c" + serial++;
        var reply = "derived".equals(route)
                ? send("/rows", "{\"row\":{\"code\":\"" + code + "\",\"mode\":\"" + mode + "\"}}")
                : send("/limits/place", "{\"code\":\"" + code + "\",\"mode\":\"" + mode + "\"}");
        String text = reply.getContentAsString();
        MATRIX.append("MATRIX|spring|" + route + "|" + mode + "|" + reply.getStatus() + "|" + text + "\n");
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/rest-status-matrix.txt"), MATRIX.toString());
        assertEquals(expected, reply.getStatus(), route + " " + mode + " " + text);
        assertTrue(String.valueOf(reply.getContentType()).startsWith("application/problem+json"), route + " " + mode);
        JsonNode problem = json.readTree(text);
        assertEquals(expected, problem.path("status").asInt(), text);
        assertEquals("Business rejection", problem.path("title").asText(), text);
    }

    /** What an unmapped code answers on the derived route: the fallback, else the name rules, else 400. */
    private static int derived(String mode, int nameRule) { return mode.equals("frozen") ? 403 : FALLBACK != 0 ? FALLBACK : nameRule; }

    /** What an unmapped code answers on the APP route: the fallback, else 400 (no name rule). */
    private static int declared(String mode) {
        return mode.equals("frozen") ? 403 : mode.equals("hold") ? 503 : FALLBACK != 0 ? FALLBACK : 400;
    }

    /** The code that matches no name rule: the fallback, else 400 (422 on the base). */
    @Test
    void anUnmappedRejectionOnTheDerivedRouteAnswers400() throws Exception {
        cell("derived", "limit", derived("limit", 400));
        // a declared status outside 4xx is not kept on a derived route: the default answers
        cell("derived", "hold", derived("hold", 400));
    }

    /** Declared status, name rules and fallback are not touched by the default. */
    @Test
    void theDeclaredStatusAndTheNameRulesStayOnTheDerivedRoute() throws Exception {
        cell("derived", "frozen", derived("frozen", 0));
        cell("derived", "missing", derived("missing", 404));
        cell("derived", "dup", derived("dup", 409));
        cell("derived", "invalid", derived("invalid", 400));
    }

    @Test
    void anUnmappedRejectionOnTheAppRoute() throws Exception {
        for (String mode : new String[] {"limit", "frozen", "missing", "dup", "invalid", "hold"}) cell("declared", mode, declared(mode));
    }

    @Test
    void anUnreadableBodyIsMalformedOnEveryRoute() throws Exception {
        for (String path : new String[] {"/rows", "/limits/place", "/api/limits.open"}) {
            var reply = send(path, "{\"mode\":");
            MATRIX.append("MATRIX|spring|" + path + "|bad-json|" + reply.getStatus() + "|" + reply.getContentAsString() + "\n");
            java.nio.file.Files.writeString(java.nio.file.Path.of("target/rest-status-matrix.txt"), MATRIX.toString());
            assertEquals(400, reply.getStatus(), path + " " + reply.getContentAsString());
            assertEquals("MALFORMED_REQUEST", json.readTree(reply.getContentAsString())
                    .path(path.startsWith("/api/") ? "error" : "code").asText());
        }
    }

    @Test
    void theEnvelopeRouteAnswers400WithTheCode() throws Exception {
        var reply = send("/api/limits.open", "{\"row\":{\"code\":\"e1\",\"mode\":\"limit\"}}");
        MATRIX.append("MATRIX|spring|envelope|limit|" + reply.getStatus() + "|" + reply.getContentAsString() + "\n");
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/rest-status-matrix.txt"), MATRIX.toString());
        assertEquals(400, reply.getStatus(), reply.getContentAsString());
        assertEquals("LIMIT_EXCEEDED", json.readTree(reply.getContentAsString()).path("error").asText());
    }

    /** Arithmetic overflow in a scenario is a business rejection on the derived route (QUANTUM_AMOUNT_ARITHMETIC). */
    @Test
    void anArithmeticFailureOnTheDerivedRouteIsAnUnmappedRejection() throws Exception {
        var reply = send("/rows", "{\"row\":{\"code\":\"a1\",\"mode\":\"arith\",\"divisor\":0}}");
        MATRIX.append("MATRIX|spring|derived|arith|" + reply.getStatus() + "|" + reply.getContentAsString() + "\n");
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/rest-status-matrix.txt"), MATRIX.toString());
        assertEquals(FALLBACK != 0 ? FALLBACK : 400, reply.getStatus(), reply.getContentAsString());
        assertEquals("QUANTUM_AMOUNT_ARITHMETIC", json.readTree(reply.getContentAsString()).path("code").asText());
    }

    @Test
    void aProjectedCalculationUsesTheSameArithmeticCode() throws Exception {
        var reply = send("/limits/place", "{\"code\":\"a2\",\"mode\":\"arith\",\"divisor\":0}");
        assertEquals(FALLBACK != 0 ? FALLBACK : 400, reply.getStatus(), reply.getContentAsString());
        assertEquals("QUANTUM_AMOUNT_ARITHMETIC", json.readTree(reply.getContentAsString()).path("code").asText());
    }

    /** A failure that is not a business rejection is not touched by the status table. */
    @Test
    void aNonBusinessFailureIsNotARejection() throws Exception {
        var reply = send("/rows", "{\"row\":{\"mode\":\"plain\"}}");
        int status = reply.getStatus();
        String body = reply.getContentAsString();
        MATRIX.append("MATRIX|spring|derived|no-key|" + status + "|" + body + "\n");
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/rest-status-matrix.txt"), MATRIX.toString());
        assertEquals(500, status, body);
        assertEquals(json.createObjectNode().put("error", "INTERNAL_ERROR"), json.readTree(body));
    }
}
