package com.servpp.generator;

import java.nio.file.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class SourceOrderIndependenceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String DECLARATIONS = """
            domain order;
            Enum Status { OPEN, DONE }
            Enum Fault { CLOSED }
            Contract Work { Status status; int value; }
            """;
    private static final String RULES = """
            domain order;
            atomic calculate finish(Work) { work.status = Status.DONE; }
            atomic check isOpen(Work) { require(work.status == Status.OPEN, Fault.CLOSED); }
            Scenario serial run(Work) { isOpen; finish; }
            """;
    private void generate(String declarationsFile, String rulesFile) throws Exception {
        Path source = temporary.newFolder().toPath(), output = temporary.newFolder().toPath();
        Files.writeString(source.resolve(declarationsFile), DECLARATIONS);
        Files.writeString(source.resolve(rulesFile), RULES);
        GeneratorUtil.execute(source.toFile(), output.resolve("yaml").toFile(), output.resolve("java").toFile(), "generated");
    }
    @Test public void declarationsFirst() throws Exception { generate("a-declarations.spp", "b-rules.spp"); }
    @Test public void rulesFirst() throws Exception { generate("z-declarations.spp", "a-rules.spp"); }

    @Test public void twoStagedAppFilesWithLocalScopesNeedNoCompleteListing() throws Exception {
        Path source = temporary.newFolder().toPath(), output = temporary.newFolder().toPath();
        Files.writeString(source.resolve("a-declarations.spp"), DECLARATIONS);
        Files.writeString(source.resolve("b-rules.spp"), RULES);
        Files.writeString(source.resolve("a-shared.app"), "domain order; scope { local { finish; } }");
        Files.writeString(source.resolve("b-flow.app"), "domain order; scope { local { isOpen; } }");
        GeneratorUtil.execute(source.toFile(), output.resolve("yaml").toFile(), output.resolve("java").toFile(), "generated");
    }
}
