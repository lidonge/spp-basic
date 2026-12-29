package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The bounded scenario loop on spring-mybatis: a collection longer than max refuses the request; otherwise the body
 * runs once per element in order. The emitted project runs the shared scenario-loop suite (shelves.spptest) with
 * -Dspp.spring.verifyGeneratedProjects=true.
 */
public class ScenarioLoopSpringTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void loopSuiteRunsOnSpring() throws Exception {
        Path source = Path.of("src", "test", "resources", "scenario-loop").toAbsolutePath();
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "develop", "--out", out.toString()});
        String review = Files.readString(out.resolve("src/main/java/com/servpp/generated/shelves/ReviewService.java"));
        assertEquals(review, 1, review.split("for \\(final ", -1).length - 1);
        assertTrue(review, review.contains(".size() > 20) {") && review.contains("throw new BusinessException(\"SCENARIO_LOOP_BOUND_EXCEEDED\")"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = out.resolve("src/test/java/com/servpp/generated/shelves/LoopStatusTest.java");
            Files.createDirectories(test.getParent());
            Files.writeString(test, """
                    package com.servpp.generated.shelves;

                    import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
                    import static org.junit.jupiter.api.Assertions.assertEquals;

                    @org.springframework.boot.test.context.SpringBootTest
                    @org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
                    class LoopStatusTest {
                        @org.springframework.beans.factory.annotation.Autowired
                        org.springframework.test.web.servlet.MockMvc http;

                        @org.junit.jupiter.api.Test void declaredStatusAppliesToLoopRefusal() throws Exception {
                            String body = "{\\"lines\\":[" + "{\\"account\\":\\"A1\\",\\"amount\\":1},".repeat(20)
                                    + "{\\"account\\":\\"A1\\",\\"amount\\":1}]}";
                            var response = http.perform(post("/shelves/positive").contentType("application/json").content(body))
                                    .andReturn().getResponse();
                            String text = response.getContentAsString();
                            assertEquals(422, response.getStatus(), text);
                            assertEquals("SCENARIO_LOOP_BOUND_EXCEEDED",
                                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(text).path("code").asText());
                        }
                    }
                    """);
            SpringTargetTest.verify(out);
            // the summary of the emitted project's run (shelves and serial suites) goes to the build log
            Files.readString(out.resolve("verify.log")).lines()
                    .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[scenario-loop spring-mybatis] " + line));
        }
    }
}
