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
        Path shared = Path.of("src", "test", "resources", "scenario-loop").toAbsolutePath();
        // Only this project exposes the failure-handler scenario over HTTP: the shared suite also runs on targets
        // whose route-level rejection status differs from the one a service call reports.
        Path source = temporary.newFolder().toPath().resolve("scenario-loop");
        Files.createDirectories(source);
        try (var files = Files.list(shared)) {
            for (Path file : files.toList()) Files.copy(file, source.resolve(file.getFileName()));
        }
        Path app = source.resolve("shelves.app");
        String model = Files.readString(app);
        String route = "web { expose countPositive; }";
        assertTrue(model, model.contains(route));
        Files.writeString(app, model.replace(route, "@parameter(path=\"noted\", method=\"POST\")\n"
                + "@payload(request=\"Batch.id=body.id, Batch.lines=body.lines, Account.code=body.code, "
                + "Account.status=body.status, Account.uses=body.uses\", "
                + "response=\"batch.visited=Batch.visited, batch.total=Batch.total\")\n"
                + "{ countOnFailure; }\nweb { expose countPositive; expose countOnFailure; }"));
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
            Path unknown = out.resolve("src/test/java/com/servpp/generated/shelves/LoopOutcomeTest.java");
            Files.writeString(unknown, """
                    package com.servpp.generated.shelves;

                    import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
                    import static org.junit.jupiter.api.Assertions.assertEquals;

                    import java.sql.Connection;
                    import java.sql.SQLException;
                    import java.util.concurrent.atomic.AtomicBoolean;
                    import javax.sql.DataSource;

                    @org.springframework.boot.test.context.SpringBootTest
                    @org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
                    class LoopOutcomeTest {
                        static final AtomicBoolean LOSE_ROLLBACK = new AtomicBoolean();

                        /** PostgreSQL-like fault: the rollback happens, but its confirmation never reaches the caller. */
                        @org.springframework.boot.test.context.TestConfiguration
                        static class LostRollback {
                            @org.springframework.context.annotation.Bean
                            static org.springframework.beans.factory.config.BeanPostProcessor lostRollback() {
                                return new org.springframework.beans.factory.config.BeanPostProcessor() {
                                    @Override public Object postProcessAfterInitialization(Object bean, String name) {
                                        if (!(bean instanceof DataSource target)) return bean;
                                        return new org.springframework.jdbc.datasource.DelegatingDataSource(target) {
                                            @Override public Connection getConnection() throws SQLException {
                                                Connection real = super.getConnection();
                                                return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                                                        Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                                                        (proxy, method, args) -> {
                                                            try {
                                                                Object result = method.invoke(real, args);
                                                                if (method.getName().equals("rollback") && LOSE_ROLLBACK.get())
                                                                    throw new SQLException("rollback confirmation lost");
                                                                return result;
                                                            } catch (java.lang.reflect.InvocationTargetException failure) {
                                                                throw failure.getCause();
                                                            }
                                                        });
                                            }
                                        };
                                    }
                                };
                            }
                        }

                        @org.springframework.beans.factory.annotation.Autowired
                        org.springframework.test.web.servlet.MockMvc http;

                        private String body(int lines) {
                            return "{\\"id\\":\\"\\",\\"lines\\":[" + "{\\"account\\":\\"A1\\",\\"amount\\":1},".repeat(lines - 1)
                                    + "{\\"account\\":\\"A1\\",\\"amount\\":1}],\\"code\\":\\"N1\\",\\"status\\":\\"A\\",\\"uses\\":0}";
                        }

                        private org.springframework.mock.web.MockHttpServletResponse noted(int lines) throws Exception {
                            return http.perform(post("/shelves/noted").contentType("application/json").content(body(lines)))
                                    .andReturn().getResponse();
                        }

                        @org.junit.jupiter.api.Test void aHandledFailureStillRepliesWhenTheLoopFits() throws Exception {
                            var response = noted(3);
                            assertEquals(200, response.getStatus(), response.getContentAsString());
                        }

                        @org.junit.jupiter.api.Test void aLoopOverItsBoundInTheFailBlockRefusesARolledBackRequest() throws Exception {
                            var response = noted(21);
                            String text = response.getContentAsString();
                            assertEquals(422, response.getStatus(), text);
                            assertEquals("SCENARIO_LOOP_BOUND_EXCEEDED",
                                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(text).path("code").asText(), text);
                        }

                        @org.junit.jupiter.api.Test void anUnknownOutcomeIsNotReplacedByTheLoopRefusal() throws Exception {
                            LOSE_ROLLBACK.set(true);
                            try {
                                var response = noted(21);
                                String text = response.getContentAsString();
                                assertEquals(503, response.getStatus(), text);
                                assertEquals("SPP_OUTCOME_UNKNOWN",
                                        new com.fasterxml.jackson.databind.ObjectMapper().readTree(text).path("code").asText(), text);
                            } finally {
                                LOSE_ROLLBACK.set(false);
                            }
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
