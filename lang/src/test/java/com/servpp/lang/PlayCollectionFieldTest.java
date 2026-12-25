package com.servpp.lang;

import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.lint.RepairDiagnostic;
import com.servpp.lang.models.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * Another domain's play leaves a collection with its owner only when the consumer domain does not declare the element
 * type: the generated consumer model could not name it. With the type declared, and within one domain, it is inherited.
 */
public class PlayCollectionFieldTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String OWNER = "domain a; Entity Pocket { String account; quantum long balance; Block[] blocks ordered by blockNo unique; } "
            + "Role Block { String blockNo; quantum long blocked; } ";
    /** The consumer's own element type of the same name (the shape of the E2/E5 review cases). */
    private static final String CONSUMER_BLOCK = "Role Block { String blockNo; long blocked; } ";
    private static final String PEEK = "Contract Ask { String account; } Role Reply { long amount; } "
            + "atomic calculate peek(Payer, Ask, Reply) { reply.amount = payer.blocks[blockNo == \"B1\"].first.blocked; } ";

    private Path write(String name, String content) throws Exception {
        var file = temporary.getRoot().toPath().resolve(name);
        Files.writeString(file, content);
        return file;
    }

    /** Compiles the owner, then the consumer domain {@code b} (or {@code a} itself) with its SPP extra and the play line. */
    private SppProject project(String consumerDomain, String consumerSpp, String play, List<RepairDiagnostic> errors) throws Exception {
        var project = new SppProject();
        boolean same = consumerDomain.equals("a");
        new SppCompiler(write("a.spp", OWNER + (same ? "Role Payer; " + consumerSpp : "")).toFile(), project).compile();
        if (!same) new SppCompiler(write("b.spp", "domain b; Role Payer; " + consumerSpp).toFile(), project).compile();
        var app = write(consumerDomain + ".app", "domain " + consumerDomain + ";\nplay Payer by a.Pocket { " + play + " }\n");
        try (var observed = CompilerDiagnostics.observeErrors(errors::add)) {
            new AppCompiler(app.toFile(), project).compile();
        }
        return project;
    }

    private SppProject project(String consumerDomain, String consumerSpp, String play) throws Exception {
        var errors = new ArrayList<RepairDiagnostic>();
        var project = project(consumerDomain, consumerSpp, play, errors);
        assertTrue(errors.toString(), errors.isEmpty());
        return project;
    }

    private static SppClass payer(SppProject project, String domain) {
        return (SppClass) project.getDomain(domain).getSppClass("Payer");
    }

    private static List<String> fieldNames(SppProject project, String domain) {
        return payer(project, domain).getSppFieldList().stream().map(f -> f.getName()).toList();
    }

    @Test public void otherDomainWithoutTheElementTypeDoesNotInheritTheCollection() throws Exception {
        var project = project("b", "", "account = account; balance = balance;");
        assertEquals(List.of("account", "balance"), fieldNames(project, "b"));
        assertEquals("a.Pocket", payer(project, "b").ownerCollection("blocks"));
        // A play that names one scalar still inherits the other scalar, and still not the collection.
        assertEquals(List.of("account", "balance"), fieldNames(project("b", "", "account = account;"), "b"));
    }

    @Test public void sameDomainKeepsInheritingTheCollection() throws Exception {
        var project = project("a", "", "account = account; balance = balance;");
        assertEquals(List.of("account", "balance", "blocks"), fieldNames(project, "a"));
    }

    /** Review case E2: the consumer declares a Block of its own, so the collection is inherited exactly as before. */
    @Test public void otherDomainDeclaringTheElementTypeInheritsTheCollection() throws Exception {
        var project = project("b", CONSUMER_BLOCK, "account = account; balance = balance;");
        assertEquals(List.of("account", "balance", "blocks"), fieldNames(project, "b"));
        assertNull(payer(project, "b").ownerCollection("blocks"));
        // An explicit mapping is accepted too.
        assertEquals(List.of("account", "blocks", "balance"),
                fieldNames(project("b", CONSUMER_BLOCK, "account = account; blocks = blocks;"), "b"));
    }

    /** Review case E3, through AppCompiler and BaseHandler.enterRolePlay: a located error on the play statement. */
    @Test public void explicitMappingWithoutTheElementTypeIsALocatedError() throws Exception {
        var errors = new ArrayList<RepairDiagnostic>();
        var project = project("b", "", "account = account; blocks = blocks;", errors);
        assertEquals(errors.toString(), 1, errors.size());
        var error = errors.get(0);
        assertTrue(error.message(), error.message().startsWith("PLAY_COLLECTION_FIELD_UNSUPPORTED")
                && error.message().contains("blocks") && error.message().contains("domain b does not declare")
                && error.message().contains("service of domain a"));
        assertTrue(error.file(), error.file().endsWith("b.app"));
        assertEquals(2, error.line());
        assertEquals(1, error.column());
        assertFalse(fieldNames(project, "b").contains("blocks"));
    }

    /** Review case E4: a consumer calculate reading the skipped collection names where it lives. */
    @Test public void calculateReadingTheSkippedCollectionGetsTheHint() throws Exception {
        var project = project("b", PEEK, "account = account; balance = balance;");
        var errors = project.getDomain("b").validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("Undefined participant attribute")
                && error.contains("PLAY_COLLECTION_FIELD_UNSUPPORTED: blocks is a collection of a.Pocket")));
    }

    /** Review case E5: with the consumer's own Block the same calculate validates as before. */
    @Test public void calculateWithTheDeclaredElementTypeValidates() throws Exception {
        var project = project("b", CONSUMER_BLOCK + PEEK, "account = account; balance = balance;");
        var errors = project.getDomain("b").validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().noneMatch(error -> error.contains("PLAY_COLLECTION_FIELD_UNSUPPORTED")
                || error.contains("Undefined participant attribute")));
    }
}
