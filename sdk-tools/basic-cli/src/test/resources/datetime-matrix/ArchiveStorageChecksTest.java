package com.servpp.generated.matrix;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Clob;
import java.time.Instant;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(classes = com.servpp.generated.Application.class,
        properties = {"spp.web-startup.enabled=false", "spp.web.envelope-enabled=true"})
@AutoConfigureMockMvc
class ArchiveStorageChecksTest {
    @Autowired MockMvc http;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @Test void M13_databaseContainsTheCanonicalNestedArray() throws Exception {
        var response = http.perform(post("/api/matrix.keepArchive").contentType("application/json").content("""
                {"archive":{"code":"sql","groups":[{"code":"g","inputs":[{"code":"i",
                "at":"2026-12-10T09:00:00.125Z","zero":"2026-12-10T09:00:00Z",
                "past":"1969-12-31T23:59:59.875Z","missing":null}]}]}}
                """)).andReturn().getResponse();
        assertEquals(200, response.getStatus(), response.getContentAsString());

        Object value = db.queryForObject("select \"GROUPS\" from \"MATRIX_ARCHIVES\" where \"CODE\" = 'sql'", Object.class);
        String stored = value instanceof Clob clob ? clob.getSubString(1, (int) clob.length()) : value.toString();
        var input = json.readTree(stored).get(0).path("inputs").get(0);
        assertEquals("2026-12-10T09:00:00.125Z", input.path("at").textValue());
        assertEquals("2026-12-10T09:00:00.000Z", input.path("zero").textValue());
        assertEquals("1969-12-31T23:59:59.875Z", input.path("past").textValue());
        assertTrue(input.path("missing").isNull());

        var version = db.execute((org.springframework.jdbc.core.ConnectionCallback<String>)
                c -> c.getMetaData().getDatabaseProductName());
        assertEquals("EXPECTED_DATABASE", version);
        if ("PostgreSQL".equals(version)) {
            assertEquals("Pacific/Auckland", db.queryForObject("show timezone", String.class));
        }
    }

    @Test void M22_springProjectionCopiesDateTimesAsValues() throws Exception {
        var source = json.readValue("""
                {"code":"source","at":"2026-12-10T09:00:00.125Z",
                "zero":"2026-12-10T09:00:00Z","past":"1969-12-31T23:59:59.875Z","missing":null}
                """, Input.class);
        var copy = (Input) com.servpp.generated.SppParticipants.copyValue(null, source, new IdentityHashMap<>());
        assertNotSame(source, copy);
        assertEquals(Instant.parse("2026-12-10T09:00:00.125Z"), copy.getAt());
        assertEquals(Instant.parse("2026-12-10T09:00:00Z"), copy.getZero());
        assertEquals(Instant.parse("1969-12-31T23:59:59.875Z"), copy.getPast());
        assertNull(copy.getMissing());
        assertTrue(com.servpp.generated.SppParticipants.sameFacts(source, copy,
                Map.of(Input.class, List.of("code", "at", "zero", "past", "missing"))));
    }
}
