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
                Scenario retrieve(Account) { readAccount(account); }
                Scenario open(Account) { readAccount(account); }
                Scenario close(Account) { readAccount(account); }
                """);
        Files.writeString(sourceDir.resolve("bank.app"), """
                domain bank;
                @parameter(path="{no}/Retrieve", method="GET")
                @payload(request="account.number=path.no, account.holder=query.holder",
                         response="AccountNumber=account.number, Holder.Name=account.holder") { retrieve; }
                @parameter(path="Open", method="POST", tag="Issuance") { open; }
                @parameter(path="{no}/Close") { close; }
                @rejectionStatus(NOT_FOUND="404", FROZEN="403", fallback="400") { }
                """);

        GeneratorUtil.execute(sourceDir.toFile(), yamlDir.toFile(), javaDir.toFile(), "com.servpp.openapi");

        var yaml = new com.fasterxml.jackson.databind.ObjectMapper(new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                .readTree(Files.readString(yamlDir.resolve("bank.spp.yaml")));
        assertEquals("holder", yaml.at("/components/schemas/Account/required/0").asText());
        assertEquals("account", yaml.at("/components/schemas/OpenRequest/required/0").asText());
        var paths = yaml.get("paths");
        var retrieve = paths.get("/bank/{no}/Retrieve");
        assertNotNull(yaml.toString(), retrieve.get("get"));
        assertNull(retrieve.get("put"));
        assertNull("a GET carries no request body", retrieve.get("get").get("requestBody"));
        assertEquals(yaml.toString(), "holder", retrieve.get("get").get("parameters").get(0).get("name").asText());
        assertEquals("query", retrieve.get("get").get("parameters").get(0).get("in").asText());
        for (String status : new String[] {"200", "400", "403", "404"})
            assertNotNull(status, retrieve.get("get").get("responses").get(status));
        var forbidden = retrieve.at("/get/responses/403");
        assertEquals("FROZEN", forbidden.at("/x-spp-codes/0").asText());
        assertEquals("string", forbidden.at("/content/application~1problem+json/schema/properties/code/type").asText());
        assertEquals("Issuance", paths.at("/~1bank~1Open/post/tags/0").asText());
        assertEquals("bank", retrieve.at("/get/tags/0").asText());
        assertNotNull("an undeclared method keeps today's PUT", paths.get("/bank/{no}/Close").get("put"));

        String catalog = Files.readString(javaDir.resolve("com/servpp/openapi/bank/catalog/BankInterface.java"));
        assertTrue(catalog, catalog.contains("new InterfaceCatalog.Operation(\"retrieve\""));
        assertTrue(catalog, catalog.contains("\"GET\", \"/bank/{no}/Retrieve\""));
        assertTrue(catalog, catalog.contains("new InterfaceCatalog.Input(\"account\", \"number\", \"path\", \"no\")"));
        assertTrue(catalog, catalog.contains("new InterfaceCatalog.Output(\"Holder.Name\", \"account\", \"holder\")"));
        assertTrue(catalog, catalog.contains("\"PUT\", \"/bank/{no}/Close\""));
        assertTrue(catalog, catalog.contains("java.util.Map.entry(\"NOT_FOUND\", 404)"));
        assertTrue(catalog, catalog.endsWith("}\n") && catalog.contains(", 400);"));
    }
}
