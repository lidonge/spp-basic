package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.app.RuleBlock;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * The APP form {@code pushdown C to P;} (hosted calculate) is retired. A project that still writes it gets a compile error
 * that names hosted push ({@code push group}) instead; {@code check pushdown strict;} for push groups stays.
 */
public class RetiredPushdownTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain arrays;
            Role Item { String id; quantum decimal(18,2) amount; }
            quantum update move(Item source, Item target) { source.amount -> target.amount : 1; }
            """;

    @Test public void theRetiredPushdownFormIsACompileErrorThatPointsToHostedPush() throws Exception {
        var failure = assertThrows(IOException.class, () -> compile(SPP, "pushdown move to pool;"));
        String message = failure.getMessage();
        assertTrue(message, message.contains("arrays.app:1:"));
        assertTrue(message, message.contains("`pushdown move to pool;`"));
        assertTrue(message, message.contains("no longer supported"));
        assertTrue(message, message.contains("removed"));
        assertTrue(message, message.contains("push group"));
        assertTrue(message, message.contains("services move"));
        assertFalse(message, message.contains("these services"));
        assertFalse(message, message.contains("\n"));
    }

    @Test public void aMissingSemicolonDoesNotPullTheNextStatementIntoTheMessage() throws Exception {
        var failure = assertThrows(IOException.class,
                () -> compile(SPP, "pushdown move to pool push group Book services move;"));
        String message = failure.getMessage();
        assertTrue(message, message.contains("no longer supported"));
        assertTrue(message, message.contains("`pushdown move to pool;`"));
        assertFalse(message, message.contains("push group Book"));
    }

    @Test public void aMissingPoolIsEchoedAsAPlaceholder() throws Exception {
        var failure = assertThrows(IOException.class, () -> compile(SPP, "pushdown move to;"));
        String message = failure.getMessage();
        assertTrue(message, message.contains("no longer supported"));
        assertTrue(message, message.contains("`pushdown move to <pool>;`"));
    }

    @Test public void theStatementMayEndTheFileWithoutASemicolon() throws Exception {
        var failure = assertThrows(IOException.class, () -> compile(SPP, "pushdown move to pool"));
        String message = failure.getMessage();
        assertTrue(message, message.contains("no longer supported"));
        assertTrue(message, message.contains("`pushdown move to pool;`"));
    }

    @Test public void otherStatementsThatStartWithPushdownGetThePlainSyntaxError() throws Exception {
        for (String statement : new String[]{"pushdown.limit = 3;", "pushdown = 3;", "pushdown move;", "pushdown move on pool;"}) {
            try {
                compile(SPP, statement);
            } catch (IOException failure) {
                String message = String.valueOf(failure.getMessage());
                assertFalse(statement + ": " + message, message.contains("no longer supported"));
                assertFalse(statement + ": " + message, message.contains("push group"));
                assertFalse(statement + ": " + message, message.contains("hosted calculate"));
            }
        }
    }

    @Test public void checkPushdownStrictForPushGroupsStillParses() throws Exception {
        var domain = compile(SPP, "push group Book services move; check pushdown strict;");
        assertNotNull(domain.getRuleBlock().getStrictPushdown());
    }

    @Test public void noPushdownDeclarationsOrArtifactsRemainInTheModel() {
        assertTrue(Arrays.stream(RuleBlock.class.getMethods()).noneMatch(m -> m.getName().equals("getPushdowns")));
        assertTrue(Arrays.stream(SppDomain.class.getMethods()).noneMatch(m -> m.getName().equals("getPushdownArtifacts")));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.servpp.lang.models.PushdownCompiler"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.servpp.pushdown.PushdownVerifier"));
    }

    @Test public void theHostedPoolRepositoryAdapterIsNoLongerSupported() throws Exception {
        var method = SppDomain.class.getDeclaredMethod("isSupportedRepositoryAdapter", String.class);
        method.setAccessible(true);
        assertFalse((Boolean) method.invoke(new SppDomain("arrays"), "qservicePool"));
        assertTrue((Boolean) method.invoke(new SppDomain("arrays"), "jdbcObjectRepository"));
    }

    private SppDomain compile(String source, String app) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("arrays.spp"), source);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        var file = Files.writeString(folder.resolve("arrays.app"), "domain arrays; " + app);
        new AppCompiler(file.toFile(), project).compile();
        return project.getSppDomainMap().get("arrays");
    }
}
