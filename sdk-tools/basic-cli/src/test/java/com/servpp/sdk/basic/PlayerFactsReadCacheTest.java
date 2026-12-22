package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A role played by a readCache row (emitPlayerFacts): non-scalar facts are projected by reference
 * (SppParticipants.projectInto), so a role that changes a nested object in place changes the cached row.
 * The generated Spring test fails until non-scalar facts go through the generated deep copy.
 */
public class PlayerFactsReadCacheTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void aRoleWritingAPlayedNestedObjectInPlaceLeavesTheCachedRowUnchanged() throws Exception {
        var source = Path.of("src/test/resources/player-facts").toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve("player-facts");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        var generated = Files.readString(output.resolve("src/main/java/com/servpp/generated/shelf/PageStore.java"));
        org.junit.Assert.assertTrue(generated, generated.contains("DocReadCacheInterception.findById"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/shelf/PlayerFactsSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/PlayerFactsSpringTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }
}
