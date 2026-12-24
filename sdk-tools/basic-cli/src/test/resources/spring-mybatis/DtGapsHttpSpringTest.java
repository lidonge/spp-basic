package com.servpp.generated.gaps;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The answer to a missing participant in the middle of a path (PARTICIPANT_MISSING) and to a Date in a request that is
 * not a calendar day written YYYY-MM-DD (SPP_DATE_INVALID), on the envelope route (400 {"error": code}), the APP routes
 * and the derived resource route (POST /rows), where the fixture declares no status and no fallback: problem+json 400.
 */
@SpringBootTest(properties = "spp.web.envelope-enabled=true")
@AutoConfigureMockMvc
class DtGapsHttpSpringTest {
    @Autowired MockMvc http;
    private final ObjectMapper json = new ObjectMapper();
    private static final java.util.concurrent.atomic.AtomicInteger SERIAL = new java.util.concurrent.atomic.AtomicInteger();

    private org.springframework.mock.web.MockHttpServletResponse send(String path, String body) throws Exception {
        return http.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
    }

    private String code() { return "c" + SERIAL.getAndIncrement(); }

    private void assertEnvelope(String path, String body, String wanted) throws Exception {
        var reply = send(path, body);
        String text = reply.getContentAsString();
        assertEquals(400, reply.getStatus(), path + " " + body + " " + text);
        assertEquals(wanted, json.readTree(text).path("error").asText(), text);
        assertNoJvmText(text);
    }

    private void assertProblem(String path, String body, String wanted) throws Exception {
        var reply = send(path, body);
        String text = reply.getContentAsString();
        assertEquals(400, reply.getStatus(), path + " " + body + " " + text);
        assertTrue(String.valueOf(reply.getContentType()).startsWith("application/problem+json"), path + " " + text);
        JsonNode problem = json.readTree(text);
        assertEquals(wanted, problem.path("code").asText(), text);
        assertEquals(400, problem.path("status").asInt(), text);
        assertEquals("Business rejection", problem.path("title").asText(), text);
        assertNoJvmText(text);
    }

    private static void assertNoJvmText(String text) {
        for (String jvm : new String[] {"NullPointer", "Cannot invoke", "TypeError", "Cannot read"}) assertFalse(text.contains(jvm), text);
    }

    private static final String[] BAD_DAYS = {"\"2026-02-30\"", "\"2026-2-3\"", "\"2026-12-10T00:00:00Z\"", "20261210", "[2026,12,10]", "\"\"", "\"+2026-12-10\""};

    @Test
    void aMissingParticipantIsRejectedOnEveryRoute() throws Exception {
        assertEnvelope("/api/gaps.open", "{\"row\":{\"code\":\"" + code() + "\"}}", "PARTICIPANT_MISSING");
        assertProblem("/rows", "{\"row\":{\"code\":\"" + code() + "\"}}", "PARTICIPANT_MISSING");
        assertProblem("/gaps/place", "{\"code\":\"" + code() + "\"}", "PARTICIPANT_MISSING");
        // outside a transaction (a readonly scenario)
        assertEnvelope("/api/gaps.peek", "{\"row\":{\"code\":\"" + code() + "\"}}", "PARTICIPANT_MISSING");
        assertProblem("/gaps/peek", "{\"code\":\"" + code() + "\"}", "PARTICIPANT_MISSING");
    }

    @Test
    void aRejectedRequestStoresNothingAndAnOwnerIsAccepted() throws Exception {
        assertEnvelope("/api/gaps.open", "{\"row\":{\"code\":\"keep\"}}", "PARTICIPANT_MISSING");
        var again = send("/api/gaps.open", "{\"row\":{\"code\":\"keep\",\"owner\":{\"code\":\"o\",\"rank\":3}}}");
        assertEquals(200, again.getStatus(), again.getContentAsString());
        assertEquals(3, json.readTree(again.getContentAsString()).path("participants").path("row").path("level").asInt(), again.getContentAsString());
    }

    @Test
    void aReplyProjectionThatReadsAMissingParticipantStaysAnAnswer() throws Exception {
        var reply = send("/gaps/quiet", "{\"code\":\"" + code() + "\"}");
        assertEquals(200, reply.getStatus(), reply.getContentAsString());
        assertNoJvmText(reply.getContentAsString());
        assertTrue(json.readTree(reply.getContentAsString()).path("rank").isMissingNode() || json.readTree(reply.getContentAsString()).path("rank").isNull()
                || json.readTree(reply.getContentAsString()).path("rank").asInt() == 0, reply.getContentAsString());
    }

    @Test
    void aBadDateIsRefusedOnEveryRoute() throws Exception {
        for (String day : BAD_DAYS) {
            assertEnvelope("/api/gaps.stamp", "{\"row\":{\"code\":\"" + code() + "\",\"day\":" + day + "}}", "SPP_DATE_INVALID");
            assertProblem("/rows", "{\"row\":{\"code\":\"" + code() + "\",\"day\":" + day + "}}", "SPP_DATE_INVALID");
            assertProblem("/gaps/day-body", "{\"code\":\"" + code() + "\",\"day\":" + day + "}", "SPP_DATE_INVALID");
        }
        for (String day : new String[] {"2026-02-30", "2026-2-3", "20261210", "abc"}) {
            assertProblem("/gaps/day-path/" + day, "{\"code\":\"" + code() + "\"}", "SPP_DATE_INVALID");
            assertProblem("/gaps/day-query?day=" + day, "{\"code\":\"" + code() + "\"}", "SPP_DATE_INVALID");
        }
    }

    @Test
    void aGoodDateAndNoDateAreAccepted() throws Exception {
        for (String path : new String[] {"/gaps/day-body"}) {
            var good = send(path, "{\"code\":\"" + code() + "\",\"day\":\"2026-12-10\"}");
            assertEquals(200, good.getStatus(), good.getContentAsString());
            assertEquals("2026-12-10", json.readTree(good.getContentAsString()).path("day").asText(), good.getContentAsString());
            var none = send(path, "{\"code\":\"" + code() + "\"}");
            assertEquals(200, none.getStatus(), none.getContentAsString());
            var nullDay = send(path, "{\"code\":\"" + code() + "\",\"day\":null}");
            assertEquals(200, nullDay.getStatus(), nullDay.getContentAsString());
        }
        var viaPath = send("/gaps/day-path/2024-02-29", "{\"code\":\"" + code() + "\"}");
        assertEquals(200, viaPath.getStatus(), viaPath.getContentAsString());
        var viaQuery = send("/gaps/day-query?day=2026-12-10", "{\"code\":\"" + code() + "\"}");
        assertEquals(200, viaQuery.getStatus(), viaQuery.getContentAsString());
        var envelope = send("/api/gaps.stamp", "{\"row\":{\"code\":\"" + code() + "\",\"day\":\"2026-12-10\"}}");
        assertEquals(200, envelope.getStatus(), envelope.getContentAsString());
        assertEquals("2026-12-10", json.readTree(envelope.getContentAsString()).path("participants").path("row").path("day").asText(), envelope.getContentAsString());
        var derived = send("/rows", "{\"row\":{\"code\":\"" + code() + "\",\"day\":\"2026-12-10\"}}");
        assertEquals(201, derived.getStatus(), derived.getContentAsString());
    }
}
