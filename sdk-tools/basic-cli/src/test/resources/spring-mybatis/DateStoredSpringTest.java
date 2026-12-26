package com.servpp.generated.stamps;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Facts stored as JSON (a participant array, a Date array) are written and read by the runtime's own mapper, never by
 * the strict request reader: what was stored before a request began to refuse the number and array forms of a Date is
 * still read back through the envelope route, with a 200 and the canonical text.
 */
@SpringBootTest(classes = com.servpp.generated.Application.class,
        properties = {"spp.web-startup.enabled=false", "spp.web.envelope-enabled=true"})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DateStoredSpringTest {
    @Autowired MockMvc http;
    @Autowired JdbcTemplate db;
    private final ObjectMapper json = new ObjectMapper();

    private org.springframework.mock.web.MockHttpServletResponse post(String path, String body) throws Exception {
        return http.perform(MockMvcRequestBuilders.post(path).contentType("application/json").content(body)).andReturn().getResponse();
    }

    private static final String KEEP = "{\"card\":{\"code\":\"s1\",\"day\":\"2026-12-10\",\"days\":[\"2026-12-10\",\"2024-02-29\"],"
            + "\"marks\":[{\"code\":\"a\",\"day\":\"2026-03-08\"},{\"code\":\"b\"}],\"lead\":{\"code\":\"L\",\"day\":\"1969-12-31\"}}}";

    @Test void aStoredDateReadsBackAsWritten() throws Exception {
        var kept = post("/api/stamps.keep", KEEP);
        assertEquals(200, kept.getStatus(), kept.getContentAsString());
        System.out.println("STORED|spring|days|" + db.queryForObject("SELECT \"DAYS\" FROM \"CARDS\" WHERE \"CODE\" = 's1'", String.class));
        System.out.println("STORED|spring|marks|" + db.queryForObject("SELECT \"MARKS\" FROM \"CARDS\" WHERE \"CODE\" = 's1'", String.class));
        var read = post("/api/stamps.show", "{\"card\":{\"code\":\"s1\"}}");
        assertEquals(200, read.getStatus(), read.getContentAsString());
        JsonNode card = json.readTree(read.getContentAsString()).path("participants").path("card");
        assertEquals("2026-12-10", card.path("days").path(0).asText(), read.getContentAsString());
        assertEquals("2026-03-08", card.path("marks").path(0).path("day").asText(), read.getContentAsString());
        assertEquals("1969-12-31", card.path("lead").path("day").asText(), read.getContentAsString());
    }

    @Test void storedNullAndEmptyCollectionsStayDistinct(@Autowired CardMapper cards) {
        var card = new Card();
        card.setCode("s2");
        card.setDays(null);
        card.setMarks(null);
        cards.insert(card);
        var stored = cards.findById("s2");
        assertNull(stored.getDays());
        assertNull(stored.getMarks());

        stored.setDays(new java.time.LocalDate[0]);
        stored.setMarks(java.util.List.of());
        cards.update(stored);
        var empty = cards.findById("s2");
        assertEquals(0, empty.getDays().length);
        assertEquals(java.util.List.of(), empty.getMarks());
    }

    @Test void aLegacyStoredDateStillReadsBack() throws Exception {
        assertEquals(200, post("/api/stamps.keep", KEEP).getStatus());
        // the format Jackson's default java.time module writes for a LocalDate: [year, month, day]
        db.update("UPDATE \"CARDS\" SET \"DAYS\" = '[[2026,12,10],[2024,2,29]]', "
                + "\"MARKS\" = '[{\"code\":\"a\",\"day\":[2026,3,8]},{\"code\":\"b\",\"day\":null}]' WHERE \"CODE\" = 's1'");
        var legacy = post("/api/stamps.show", "{\"card\":{\"code\":\"s1\"}}");
        assertEquals(200, legacy.getStatus(), legacy.getContentAsString());
        JsonNode card = json.readTree(legacy.getContentAsString()).path("participants").path("card");
        assertEquals("2026-12-10", card.path("days").path(0).asText(), legacy.getContentAsString());
        assertEquals("2024-02-29", card.path("days").path(1).asText(), legacy.getContentAsString());
        assertEquals("2026-03-08", card.path("marks").path(0).path("day").asText(), legacy.getContentAsString());
        assertTrue(card.path("marks").path(1).path("day").isNull(), legacy.getContentAsString());
        var refused = post("/api/stamps.keep", "{\"card\":{\"code\":\"s2\",\"days\":[[2026,12,10]]}}");
        assertEquals(400, refused.getStatus(), refused.getContentAsString());
        assertEquals("SPP_DATE_INVALID", json.readTree(refused.getContentAsString()).path("error").asText());
    }
}
