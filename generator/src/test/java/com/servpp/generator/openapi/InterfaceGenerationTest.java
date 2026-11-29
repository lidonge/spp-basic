package com.servpp.generator.openapi;

import com.servpp.generator.GeneratorUtil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.Test;

import static org.junit.Assert.*;

/** APP interface declarations: HTTP method per scenario, GET query parameters, rejection statuses in OpenAPI and catalog. */
public class InterfaceGenerationTest {
    @Test public void declaredMethodQueryAndRejectionStatusesReachOpenApiAndCatalog() throws Exception {
        Path sourceDir = Files.createTempDirectory("spp-interface-src");
        Path yamlDir = Files.createTempDirectory("spp-interface-yaml");
        Path javaDir = Files.createTempDirectory("spp-interface-java");
        Files.writeString(sourceDir.resolve("bank.spp"), """
                domain bank;
                Enum Fault { NOT_FOUND, FROZEN }
                Entity Account short account { String number; String holder; }
                atomic query readAccount(Account);
                Scenario serial retrieve(Account) { readAccount(account); }
                Scenario serial open(Account) { readAccount(account); }
                Scenario serial close(Account) { readAccount(account); }
                """);
        Files.writeString(sourceDir.resolve("bank.app"), """
                domain bank;
                @parameter(path="{no}/Retrieve", method="GET")
                @payload(request="account.number=path.no, account.holder=query.holder",
                         response="AccountNumber=account.number, Holder.Name=account.holder") { retrieve; }
                @parameter(path="Open", method="POST") { open; }
                @parameter(path="{no}/Close") { close; }
                @rejectionStatus(NOT_FOUND="404", FROZEN="403", fallback="400") { }
                """);

        GeneratorUtil.execute(sourceDir.toFile(), yamlDir.toFile(), javaDir.toFile(), "com.servpp.openapi");

        var yaml = new com.fasterxml.jackson.databind.ObjectMapper(new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                .readTree(Files.readString(yamlDir.resolve("bank.spp.yaml")));
        var paths = yaml.get("paths");
        var retrieve = paths.get("/bank/{no}/Retrieve");
        assertNotNull(yaml.toString(), retrieve.get("get"));
        assertNull(retrieve.get("put"));
        assertNull("a GET carries no request body", retrieve.get("get").get("requestBody"));
        assertEquals(yaml.toString(), "holder", retrieve.get("get").get("parameters").get(0).get("name").asText());
        assertEquals("query", retrieve.get("get").get("parameters").get(0).get("in").asText());
        for (String status : new String[] {"200", "400", "403", "404"})
            assertNotNull(status, retrieve.get("get").get("responses").get(status));
        assertNotNull(paths.get("/bank/Open").get("post"));
        assertNotNull("an undeclared method keeps today's PUT", paths.get("/bank/{no}/Close").get("put"));

        var catalog = new Properties();
        try (var in = Files.newInputStream(javaDir.getParent().resolve("resources/META-INF/spp/interface.properties"))) {
            catalog.load(in);
        }
        assertEquals("3", catalog.getProperty("operation.count"));
        assertEquals("PUT", catalog.getProperty("operation.2.method"));
        assertEquals("GET", catalog.getProperty("operation.0.method"));
        assertEquals("/bank/{no}/Retrieve", catalog.getProperty("operation.0.path"));
        assertEquals("account.number=path.no", catalog.getProperty("operation.0.in.0"));
        assertEquals("Holder.Name=account.holder", catalog.getProperty("operation.0.out.1"));
        assertEquals("404", catalog.getProperty("status.NOT_FOUND"));
        assertEquals("400", catalog.getProperty("status.fallback"));
    }
}
