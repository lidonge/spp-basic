package com.servpp.generated.box;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest
@AutoConfigureMockMvc
class ScalarArraySchemaTest {
    @Autowired MockMvc http;

    @Test void itemsAreNullableInBothDirections() throws Exception {
        var api = new ObjectMapper().readTree(http.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
        for (String name : new String[]{"EchoRequest", "EchoResponse"}) {
            var box = api.at("/components/schemas/" + name + "/properties/box/$ref").asText();
            var properties = api.at(box.substring(1)).path("properties");
            for (String field : new String[]{"names", "counts", "sizes", "amounts", "flags", "days", "kinds"}) {
                var array = properties.path(field);
                // Springdoc serves OpenAPI 3.1, where null is a member of the type union.
                assertTrue(array.at("/items/type").toString().contains("\"null\""), name + " " + field + " " + array);
                assertFalse(array.path("type").toString().contains("\"null\""));
            }
        }
    }
}
