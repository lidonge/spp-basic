package ex.unset.unset;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = ex.unset.Application.class,
        properties = {"spp.web-startup.enabled=false", "spp.web.envelope-enabled=true"})
@AutoConfigureMockMvc
class UnsetListsSpringTest {
    @Autowired MockMvc http;
    private final ObjectMapper json = new ObjectMapper();

    private JsonNode reply(String path, String request) throws Exception {
        var response = http.perform(post(path).contentType("application/json").content(request)).andReturn().getResponse();
        assertEquals(200, response.getStatus(), response.getContentAsString());
        return json.readTree(response.getContentAsString());
    }

    private void assertEmptyLists(JsonNode bag) {
        var empty = json.createArrayNode();
        assertAll(bag.toString(),
                () -> assertEquals(empty, bag.path("crates")),
                () -> assertEquals(empty, bag.path("marks")),
                () -> assertEquals(empty, bag.at("/pivot/placed")));
    }

    @Test void omittedListsAndUnassignedListsOnANewCrateAreEmpty() throws Exception {
        String request = "{\"bag\":{}}";
        assertEmptyLists(reply("/api/unset.sumUp", request).at("/participants/bag"));
        assertEmptyLists(reply("/unset/sum-up", request).path("bag"));
    }

    @Test void elementsKeepSuppliedValuesAndDefaultMissingLists() throws Exception {
        String request = """
                {"bag":{"crates":[{},{"placed":[2,3]}]}}
                """;
        var crates = reply("/unset/sum-up", request).at("/bag/crates");
        assertEquals(json.createArrayNode(), crates.at("/0/placed"));
        assertEquals(json.readTree("[2,3]"), crates.at("/1/placed"));
    }
}
