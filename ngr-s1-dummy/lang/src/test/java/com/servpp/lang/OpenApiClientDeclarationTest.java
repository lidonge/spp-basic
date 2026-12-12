package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.io.File;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

/** PHY openApiClient remote adapter: compile-time configuration checks. */
public class OpenApiClientDeclarationTest {
    private SppDomain compile(String config) throws Exception {
        File dir = Files.createTempDirectory("spp-openapi-client").toFile();
        Files.writeString(new File(dir, "directory.spp").toPath(), """
                domain directory;
                Reference Customer { business("Customer reference") String customerNumber; String name; }
                atomic query queryCustomer(Customer customer);
                """);
        Files.writeString(new File(dir, "directory.app").toPath(), "domain directory; scope { remote { queryCustomer; } }");
        Files.writeString(new File(dir, "directory.phy").toPath(),
                "domain directory; phy { remote queryCustomer { adapter openApiClient; " + config + " } }");
        SppProject project = new SppProject();
        new SppCompiler(new File(dir, "directory.spp"), project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(new File(dir, "directory.app"), project).compile();
        new AppCompiler(new File(dir, "directory.phy"), project).compile();
        return project.getSppDomainMap().get("directory");
    }

    @Test public void acceptsAFullDeclarationAndPlaceholderBaseUrls() throws Exception {
        var errors = compile("config baseUrl = \"${directory.base:http://h/api}\"; config method = \"GET\"; "
                + "config path = \"/Customer/{customerNumber}\";").validateAppDeclarations();
        assertFalse(errors.toString(), errors.stream().anyMatch(e -> e.contains("openApiClient")));
    }

    @Test public void rejectsMissingOrMalformedConfiguration() throws Exception {
        var errors = compile("config method = \"FETCH\"; config path = \"Customer\";").validateAppDeclarations();
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("openApiClient config baseUrl must not be blank")));
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("openApiClient config path must start with /")));
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("openApiClient config method must be")));
        errors = compile("config baseUrl = \"ftp://h\"; config path = \"/x\";").validateAppDeclarations();
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("baseUrl must be an absolute http or https URI")));
    }
}
