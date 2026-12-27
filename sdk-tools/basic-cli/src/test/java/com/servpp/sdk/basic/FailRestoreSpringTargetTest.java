package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Defect native-fail-restore on spring-mybatis: the fail block sees the request values (suite resources/fail-restore). */
public class FailRestoreSpringTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void failBlockSeesTheRequestValuesOnSpring() throws Exception {
        Path source = Path.of("src", "test", "resources", "fail-restore").toAbsolutePath();
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "develop", "--out", out.toString()});
        // An extension can replace the HTTP resolver. Domain services must still compile.
        Path resolver = out.resolve("src/main/java/com/servpp/generated/InfrastructureFailures.java");
        Files.delete(resolver);
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = out.resolve("src/test/java/com/servpp/generated/shelves/SettlementOutcomeSpringTest.java");
            Files.copy(Path.of("src/test/resources/spring-mybatis/SettlementOutcomeSpringTest.java"), test);
            SpringTargetTest.verify(out);
            // the summary of the emitted project's run (shelves and serial suites) goes to the build log
            Files.readString(out.resolve("verify.log")).lines()
                    .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[fail-restore spring-mybatis] " + line));
        }
    }
}
