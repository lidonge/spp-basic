package com.servpp.generated.kinds;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** A request body the server cannot decode answers 400 on the envelope route and on the APP REST route. */
@SpringBootTest(properties = "spp.web.envelope-enabled=true")
@AutoConfigureMockMvc
class EnumRequestSpringTest {
    @Autowired MockMvc http;

    @Test
    void aNullParticipantIsMalformed() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String path : java.util.List.of("/api/kinds.inspect", "/api/kinds.plain", "/kinds/classify")) {
            String lines = "{\"lines\":[{\"n\":1},null]}";
            String body = path.endsWith("plain") ? "{\"item\":" + lines + "}" : lines;
            var reply = http.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
            assertEquals(400, reply.getStatus(), path + " " + reply.getContentAsString());
            assertEquals("MALFORMED_REQUEST", json.readTree(reply.getContentAsString()).path(path.startsWith("/api/") ? "error" : "code").asText());
        }
        var valid = http.perform(post("/api/kinds.inspect").contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{}]}")).andReturn().getResponse();
        assertEquals(200, valid.getStatus(), valid.getContentAsString());
    }

    @Test
    void anUnknownEnumCodeAndBadJsonAreClientErrorsOnBothRoutes() throws Exception {
        String[][] routes = {{"envelope", "/api/kinds.plain"}, {"rest", "/kinds/classify"}};
        String[][] inputs = {{"unknown-enum", "{\"item\":{\"kind\":\"NOPE\"},\"kind\":\"NOPE\"}"}, {"bad-json", "{\"kind\":"}};
        var matrix = new StringBuilder();
        for (String[] route : routes) for (String[] input : inputs) {
            var reply = http.perform(post(route[1]).contentType(MediaType.APPLICATION_JSON).content(input[1])).andReturn().getResponse();
            matrix.append("MATRIX|spring|" + route[0] + "|" + input[0] + "|" + reply.getStatus() + "|" + reply.getContentAsString() + "\n");
            java.nio.file.Files.writeString(java.nio.file.Path.of("target/enum-matrix.txt"), matrix.toString());
            assertEquals(400, reply.getStatus(), route[0] + " " + input[0] + " " + reply.getContentAsString());
        }
    }
}
