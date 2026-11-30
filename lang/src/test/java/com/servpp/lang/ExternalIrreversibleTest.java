package com.servpp.lang;

import static org.junit.Assert.*;

import com.servpp.lang.models.*;
import java.nio.file.*;
import java.util.List;
import org.junit.Test;

/** APP marker {@code irreversible} on a remote atomic, its compile check, and the external-ordering advice. */
public class ExternalIrreversibleTest {
    private static final String DEFINITIONS = """
            domain pay;
            Role Account { String id; }
            Contract Payment { Account account; }
            atomic update submitVendor(Account account);
            atomic update cancelVendor(Account account);
            atomic update bookLocal(Account account);
            atomic update bookMore(Account account);
            """;

    private SppDomain compile(String remote, String body) throws Exception {
        Path dir = Files.createTempDirectory("irreversible");
        Files.writeString(dir.resolve("pay.spp"), DEFINITIONS + "Scenario serial settle(Account, Payment) { " + body + " }");
        Files.writeString(dir.resolve("pay.app"), "domain pay; scope { local { bookLocal; bookMore; } remote { " + remote + " } }");
        var project = new SppProject();
        new SppCompiler(dir.resolve("pay.spp").toFile(), project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(dir.resolve("pay.app").toFile(), project).compile();
        return project.getDomain("pay");
    }

    private static final String IRREVERSIBLE = "irreversible submitVendor; cancelVendor;";

    @Test public void theMarkerIsCarriedIntoTheGeneratedServiceMetadata() throws Exception {
        var domain = compile(IRREVERSIBLE, "transaction { bookLocal; }");
        assertEquals(List.of(), domain.validateIrreversibleDeclarations());
        var vendor = (SppService) domain.getSppClass("SubmitVendor");
        assertTrue(vendor.getScopeItem().isIrreversible());
        assertTrue(vendor.getScopeMetadataMethods().contains("isIrreversibleExternal() { return true; }"));
        assertFalse(((SppService) domain.getSppClass("CancelVendor")).getScopeMetadataMethods().contains("isIrreversibleExternal"));
    }

    @Test public void theMarkerBelongsOnARemoteAtomicOnly() throws Exception {
        Path dir = Files.createTempDirectory("irreversible");
        Files.writeString(dir.resolve("pay.spp"), DEFINITIONS + "Scenario serial settle(Account, Payment) { transaction { bookLocal; } }");
        Files.writeString(dir.resolve("pay.app"), "domain pay; scope { local { irreversible bookLocal; bookMore; } remote { submitVendor; cancelVendor; } }");
        var project = new SppProject();
        new SppCompiler(dir.resolve("pay.spp").toFile(), project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(dir.resolve("pay.app").toFile(), project).compile();
        var errors = project.getDomain("pay").validateIrreversibleDeclarations();
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("remote atomic update")));
    }

    @Test public void anIrreversibleServiceCannotAlsoDeclareATechnicalReverse() throws Exception {
        var domain = compile("irreversible remoteCompensate(cancelVendor) submitVendor; cancelVendor;", "transaction { bookLocal; }");
        assertTrue(domain.validateIrreversibleDeclarations().stream().anyMatch(error -> error.contains("cannot declare remoteCompensate")));
    }

    @Test public void aTransactionThatCanFailAfterAnIrreversibleCallNeedsAFailBlock() throws Exception {
        var unhandled = compile(IRREVERSIBLE, "transaction { submitVendor; bookLocal; }");
        assertTrue(unhandled.validateIrreversibleDeclarations().toString(),
                unhandled.validateIrreversibleDeclarations().stream().anyMatch(error ->
                        error.contains("can fail after the irreversible call submitVendor") && error.contains("fail block")));
        var handled = compile(IRREVERSIBLE, "transaction { submitVendor; bookLocal; } fail { transaction { cancelVendor; } }");
        assertEquals(List.of(), handled.validateIrreversibleDeclarations());
    }

    @Test public void anIrreversibleCallThatIsLastCannotBeFollowedByAFailure() throws Exception {
        assertEquals(List.of(), compile(IRREVERSIBLE, "transaction { bookLocal; submitVendor; }").validateIrreversibleDeclarations());
    }

    @Test public void externalBeforeLocalIsOnlyAdvice() throws Exception {
        var early = compile(IRREVERSIBLE, "transaction { submitVendor; bookLocal; } fail { transaction { cancelVendor; } }");
        assertTrue(early.unusedParticipantWarnings().toString(), early.unusedParticipantWarnings().stream().anyMatch(warning ->
                warning.contains("[SPP_EXTERNAL_BEFORE_LOCAL]") && warning.contains("local domain transactions first")));
        var ordered = compile(IRREVERSIBLE, "transaction { bookLocal; submitVendor; }");
        assertTrue(ordered.unusedParticipantWarnings().stream().noneMatch(warning -> warning.contains("SPP_EXTERNAL_BEFORE_LOCAL")));
    }
}
