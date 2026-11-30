package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.app.BlankPolicy;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** The APP {@code key} marker of a blank policy: syntax and validation. */
public class BlankableKeyDeclarationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private SppDomain compile(String policy) throws Exception {
        var dir = temp.newFolder().toPath();
        var project = new SppProject();
        var spp = dir.resolve("rates.spp");
        Files.writeString(spp, """
                domain rates;
                Entity Rate { String(2) quoteType; String(2) currency; String(8) note; int rank; }
                """);
        new SppCompiler(spp.toFile(), project).compile();
        var app = dir.resolve("rates.app");
        Files.writeString(app, """
                domain rates;
                tables entities { table RATES(Rate) { primarykey(Rate.quoteType, Rate.currency); index(Rate.note); } }
                """ + policy);
        new AppCompiler(app.toFile(), project).compile();
        return project.getDomain("rates");
    }

    private List<String> errors(String policy) throws Exception {
        return compile(policy).validateAppDeclarations();
    }

    @Test public void keyMarkerOnAPrimaryKeyPartIsAccepted() throws Exception {
        var domain = compile("blank Rate.quoteType { read: null, \"\", spaces; write: \"\"; key; }");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        var policy = BlankPolicy.declaredKey(domain, "Rate", "quoteType");
        assertNotNull(policy);
        assertTrue(policy.readsNull() && policy.readsEmpty() && policy.readsSpaces());
        assertNull("only the declared part", BlankPolicy.declaredKey(domain, "Rate", "currency"));
    }

    @Test public void keyMarkerOnAnIndexFieldIsAccepted() throws Exception {
        var errors = errors("blank Rate.note { read: \"\"; write: \"\"; key; }");
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void policyWithoutKeyMarkerDeclaresNoBlankableKey() throws Exception {
        var domain = compile("blank Rate.quoteType { read: null, \"\"; write: \"\"; }");
        assertTrue(domain.validateAppDeclarations().isEmpty());
        assertNull(BlankPolicy.declaredKey(domain, "Rate", "quoteType"));
    }

    @Test public void keyMarkerOnANonKeyFieldIsRejected() throws Exception {
        var errors = errors("blank Rate.rank { read: \"\"; write: \"\"; key; }");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("Rate.rank")));
        errors = errors("blank Rate.memo { read: \"\"; write: \"\"; key; }");
        assertFalse(errors.isEmpty());
    }

    @Test public void keyMarkerNeedsAFieldTarget() throws Exception {
        var table = errors("blank RATES { read: \"\"; write: \"\"; key; }");
        assertTrue(table.toString(), table.stream().anyMatch(e -> e.contains("key marker")));
        var deployment = errors("blank { read: \"\"; write: \"\"; key; }");
        assertTrue(deployment.toString(), deployment.stream().anyMatch(e -> e.contains("key marker")));
    }

    @Test public void keyPartCannotWriteNull() throws Exception {
        var errors = errors("blank Rate.quoteType { read: null; write: null; key; }");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("non-null")));
    }
}
