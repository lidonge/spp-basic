package com.servpp.generator.openapi;

import com.servpp.lang.AppCompiler;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.models.*;
import java.nio.file.*;
import javax.tools.ToolProvider;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * NGR LocalTx b2: a source block of AT and QUANTUM updates is emitted as generated LocalTx stages
 * ({@code LocalBlocks.staged}, quantum stage first) and the emitted code compiles against the runtime.
 */
public class StagedLocalTxGenerationTest {
    @Test public void mixedBlockEmitsCompilingLocalTxStages() throws Exception {
        Path root = Files.createTempDirectory("spp-staged-localtx");
        Files.writeString(root.resolve("rules.spp"), "domain rules; Role Values { quantum decimal amount; } "
                + "atomic update save(Values v); quantum update change(Values v) { v.amount += 1; } "
                + "Scenario commit(Values v) { transaction { save(v); change(v); } }");
        Files.writeString(root.resolve("rules.app"), "domain rules; transactions { default at resource records; } "
                + "scope { local { at resource(records) save; quantum resource(ledger, Values.amount) change; commit; } }");
        SppProject project = new SppProject();
        new SppCompiler(root.resolve("rules.spp").toFile(), project).compile();
        new AppCompiler(root.resolve("rules.app").toFile(), project).compile();
        SppDomain domain = project.getDomain("rules");
        assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
        String body = ((SppService) domain.getSppClass("Commit")).getScenarioBodyJava();
        assertTrue(body, body.contains("com.servpp.service.ngr.LocalBlocks.staged("));
        assertFalse(body, body.contains("ScenarioStages") || body.contains("ScenarioTx."));
        assertTrue(body, body.indexOf("TransactionMode.QUANTUM") < body.indexOf("TransactionMode.AT"));
        assertTrue(body, body.contains("change.$body(") && body.contains("save.$body("));
        Files.writeString(root.resolve("Fixture.java"), """
                import com.servpp.service.*;
                public class Fixture {
                    public static class Values { }
                    public static class Update implements Service {
                        final String name; Update(String name) { this.name = name; }
                        public String getName() { return name; }
                        public Object execute(Object... args) { return null; }
                        public void $body(com.servpp.service.ngr.LocalTx tx, Values v) { }
                    }
                    private static final Update save = new Update("save"), change = new Update("change");
                    public static void run(Values v) {
                %s
                    }
                }
                """.formatted(body));
        assertEquals("generated stages must compile", 0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-classpath", System.getProperty("java.class.path"), "-d", root.toString(), root.resolve("Fixture.java").toString()));
    }
}
