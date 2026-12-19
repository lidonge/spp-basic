package com.servpp.generated.listing;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** A-571: both interface blocks of one scenario answer with their own projection; a collection scenario takes a route. */
@SpringBootTest
@AutoConfigureMockMvc
class ListingRoutesSpringTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;

    @Test
    void eachInterfaceBlockIsItsOwnRoute() throws Exception {
        var primary = http.perform(post("/listing/entries/g1").param("code", "c1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"entry\":{\"details\":\"d\",\"order\":2}}"))
                .andReturn().getResponse();
        assertEquals(200, primary.getStatus(), primary.getContentAsString());
        var first = json.readTree(primary.getContentAsString());
        assertEquals("g1", first.at("/reference").asText());
        assertEquals("c1", first.at("/record/code").asText());
        assertEquals(3, first.at("/sequence").asInt());
        assertFalse(first.has("Group"));

        var alias = http.perform(put("/listing/Groups/g2/Entries/e2/Preview")
                .contentType(MediaType.APPLICATION_JSON).content("{\"Order\":4}")).andReturn().getResponse();
        assertEquals(200, alias.getStatus(), alias.getContentAsString());
        var second = json.readTree(alias.getContentAsString());
        assertEquals("g2", second.at("/Group/Reference").asText());
        assertEquals("e2", second.at("/Group/Entry").asText());
        assertEquals(5, second.at("/NextOrder").asInt());
        assertFalse(second.has("reference"));

        var range = http.perform(get("/listing/ranges/x").param("from", "B").param("at", "1")).andReturn().getResponse();
        assertEquals(200, range.getStatus(), range.getContentAsString());
        assertTrue(json.readTree(range.getContentAsString()).path("results").isArray(), range.getContentAsString());

        var omitted = http.perform(post("/listing/entries/g1").param("code", "c1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"entry\":{\"details\":null,\"order\":2}}"))
                .andReturn().getResponse();
        assertEquals(200, omitted.getStatus());
        assertEquals("{\"record\":{\"code\":\"c1\"},\"reference\":\"g1\",\"sequence\":3}", omitted.getContentAsString());

        var malformed = http.perform(post("/listing/entries/g1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"entry\":{\"order\":{}}}"))
                .andReturn().getResponse();
        assertEquals(400, malformed.getStatus());
        assertEquals("application/problem+json", malformed.getContentType());
        assertEquals("MALFORMED_REQUEST", json.readTree(malformed.getContentAsString()).path("code").asText());

        var api = json.readTree(http.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
        assertFalse(api.at("/paths/~1listing~1entries~1{id}/post").isMissingNode());
        assertFalse(api.at("/paths/~1listing~1Groups~1{groupId}~1Entries~1{entryId}~1Preview/put").isMissingNode());
    }
}
