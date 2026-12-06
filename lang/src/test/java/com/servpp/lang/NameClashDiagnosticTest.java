package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class NameClashDiagnosticTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private java.util.List<String> errors(String body) throws IOException {
        var source = temporary.newFile();
        Files.writeString(source.toPath(), "domain rates;\n" + body);
        var project = new SppProject();
        try {
            new SppCompiler(source, project).compile();
        } catch (IOException | RuntimeException failed) {
            return java.util.List.of(String.valueOf(failed.getMessage()));
        }
        return project.getSppDomainMap().get("rates").validateAppDeclarations();
    }

    @Test public void calculateNamedLikeARoleNamesTheClash() throws Exception {
        for (String body : new String[]{
                "Role FlatRate { int rate; }\natomic calculate flatRate(FlatRate) { FlatRate.rate = 1; }\n",
                "atomic calculate flatRate(FlatRate) { FlatRate.rate = 1; }\nRole FlatRate { int rate; }\n"}) {
            var found = errors(body);
            assertTrue(found.toString(), found.stream().anyMatch(e -> e.contains("Name clash") && e.contains("flatRate") && e.contains("FlatRate")
                    && e.contains("first letter")));
            assertFalse(found.toString(), found.stream().anyMatch(e -> e.contains("Duplicate service declaration")));
        }
    }

    @Test public void aRealDuplicateCalculateKeepsItsMessage() throws Exception {
        var found = errors("Role Rate { int rate; }\natomic calculate bump(Rate) { Rate.rate = 1; }\natomic calculate bump(Rate) { Rate.rate = 2; }\n");
        assertTrue(found.toString(), found.stream().anyMatch(e -> e.contains("Duplicate service declaration: bump")));
    }
}
