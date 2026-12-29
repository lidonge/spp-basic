package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.InterfaceDeclarations;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class InterfaceDeclarationsTest {
    @Test public void retryBudgetAndConflictStatusAreDomainPolicies() throws Exception {
        assertEquals(3, InterfaceDeclarations.optimisticRetries(compile("")));
        var domain = compile("""
                @optimisticRetry(retries="2") { }
                @rejectionStatus(PERSISTENCE_VERSION_CONFLICT="409", SCENARIO_LOOP_BOUND_EXCEEDED="422") { }
                """);
        var errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        assertEquals(2, InterfaceDeclarations.optimisticRetries(domain));
        assertEquals(409, (int) InterfaceDeclarations.rejectionStatuses(domain).get("PERSISTENCE_VERSION_CONFLICT"));
        assertEquals(422, (int) InterfaceDeclarations.rejectionStatuses(domain).get("SCENARIO_LOOP_BOUND_EXCEEDED"));
        rejects("@optimisticRetry(retries=\"-1\") { }", "non-negative integer");
    }

    private SppDomain compile(String app) throws Exception {
        var spp = Files.createTempFile("spp-interface", ".spp");
        var appFile = Files.createTempFile("spp-interface", ".app");
        try {
            Files.writeString(spp, "domain bank; Enum Fault { NOT_FOUND, FROZEN, LOCKED:\"L100\" } Enum Other { HELD:\"L100\" } "
                    + "Entity Account short account { String number; String holder; } "
                    + "atomic query readAccount(Account); "
                    + "Scenario retrieve(Account) { readAccount(account); } "
                    + "Scenario close(Account) { readAccount(account); }");
            Files.writeString(appFile, "domain bank; " + app);
            var project = new SppProject();
            new SppCompiler(spp.toFile(), project).compile();
            new AppCompiler(appFile.toFile(), project).compile();
            var domain = project.getSppDomainMap().get("bank");
            domain.dealAnnotations(domain.getRuleBlock().getAppAnnotationList());
            return domain;
        } finally {
            Files.deleteIfExists(spp);
            Files.deleteIfExists(appFile);
        }
    }

    private static final String VALID = """
            @parameter(path="{no}/Retrieve", method="get")
            @payload(request="account.number=path.no, account.holder=query.holder",
                     response="AccountNumber=account.number, Holder.Name=account.holder") { retrieve; }
            @rejectionStatus(NOT_FOUND="404", fallback="400") { }
            """;

    @Test public void parsesVerbPathQueryShapingAndRejectionStatuses() throws Exception {
        var domain = compile(VALID);
        var errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        var operation = InterfaceDeclarations.operation((SppService) domain.getSppClass("Retrieve"));
        assertEquals("GET", operation.method());
        assertEquals("{no}/Retrieve", operation.path());
        assertEquals(List.of("holder"), operation.queryNames());
        assertEquals("number", operation.request().get(0).field());
        assertEquals("path", operation.request().get(0).kind());
        assertEquals("Holder.Name", operation.response().get(1).wireName());
        assertEquals(404, (int) InterfaceDeclarations.rejectionStatuses(domain).get("NOT_FOUND"));
        assertEquals(400, (int) InterfaceDeclarations.fallbackStatus(domain));
        assertNull(InterfaceDeclarations.operation((SppService) domain.getSppClass("Close")));
    }

    @Test public void aStatusDeclaredByMemberNameAlsoAppliesToTheWireCodeOfThatMember() throws Exception {
        var domain = compile("@rejectionStatus(LOCKED=\"423\", NOT_FOUND=\"404\", L100=\"409\") { }");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        var statuses = InterfaceDeclarations.rejectionStatuses(domain);
        assertEquals("the member name stays a key", 423, (int) statuses.get("LOCKED"));
        assertEquals("a declared wire code wins over the one derived from a member name", 409, (int) statuses.get("L100"));
        assertEquals("a member without a wire value is its own wire code", 404, (int) statuses.get("NOT_FOUND"));
        var derived = InterfaceDeclarations.rejectionStatuses(compile("@rejectionStatus(LOCKED=\"423\") { }"));
        assertEquals("the runtime looks the status up by the wire code of the rejection", 423, (int) derived.get("L100"));
    }

    @Test public void twoMembersOfOneWireCodeMustNotDeclareDifferentStatuses() throws Exception {
        rejects("@rejectionStatus(LOCKED=\"423\", HELD=\"409\") { }", "share the wire code L100");
    }

    private void rejects(String app, String diagnostic) throws Exception {
        var errors = compile(app).validateAppDeclarations();
        assertTrue(errors.toString(), errors.stream().anyMatch(message -> message.contains(diagnostic)));
    }

    @Test public void rejectsInconsistentDeclarations() throws Exception {
        rejects("@parameter(path=\"x\", method=\"FETCH\") { retrieve; }", "unsupported HTTP method FETCH");
        rejects("@parameter(path=\"{no}/x\", method=\"GET\") @payload(request=\"account.number=path.no, account.holder=body.Holder\") { retrieve; }",
                "carries no body");
        rejects("@parameter(path=\"{no}/x\") @payload(request=\"account.number=path.other\") { retrieve; }",
                "path has no {other}");
        rejects("@parameter(path=\"{no}/x\") @payload(request=\"account.holder=query.h\") { retrieve; }",
                "path {no} is not mapped");
        rejects("@payload(request=\"nobody.number=query.n\") { retrieve; }", "unknown participant nobody");
        rejects("@payload(response=\"Out=account.missing\") { retrieve; }", "unknown field account.missing");
        rejects("@payload(request=\"account.number\") { retrieve; }", "participant.field=source");
        rejects("@payload(request=\"account.number=cookie.n\") { retrieve; }", "path., query., body. or generate.uuid");
        rejects("@payload(request=\"account.number=generate.guid\") { retrieve; }", "can only generate uuid");
        rejects("@rejectionStatus(NO_SUCH_CODE=\"404\") { }", "not a member of any enum");
        rejects("@rejectionStatus(NOT_FOUND=\"999\") { }", "HTTP status 100..599");
    }

    /** each APP interface block on one scenario is its own operation (route, tag and projection). */
    @Test public void severalBlocksOnOneScenarioAreSeparateOperations() throws Exception {
        var domain = compile("""
                @parameter(path="Account/{no}/Retrieve", method="GET", tag="Accounts")
                @payload(request="account.number=path.no", response="AccountNumber=account.number") { retrieve; }
                @parameter(path="Holder/{holderId}/Account/Retrieve", method="GET", tag="Holders")
                @payload(request="account.holder=path.holderId", response="Holder.Name=account.holder") { retrieve; }
                @parameter(tag="Ignored") { close; }
                """);
        var errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        var retrieve = (SppService) domain.getSppClass("Retrieve");
        var operations = InterfaceDeclarations.operations(retrieve);
        assertEquals(2, operations.size());
        assertEquals("Account/{no}/Retrieve", operations.get(0).path());
        assertEquals("Holder/{holderId}/Account/Retrieve", operations.get(1).path());
        assertEquals("holderId", operations.get(1).request().getFirst().name());
        assertEquals("Holder.Name", operations.get(1).response().getFirst().wireName());
        assertEquals(operations.get(0), InterfaceDeclarations.operation(retrieve));
        assertEquals("Accounts", InterfaceDeclarations.tag(retrieve, operations.get(0), "bank"));
        assertEquals("Holders", InterfaceDeclarations.tag(retrieve, operations.get(1), "bank"));
        // A tag-only block is grouping, not an operation.
        assertTrue(InterfaceDeclarations.operations((SppService) domain.getSppClass("Close")).isEmpty());
    }

    /** a second block that resolves to the same method and path is an error, no longer silently ignored. */
    @Test public void aRepeatedRouteOnOneScenarioIsAnError() throws Exception {
        rejects("""
                @parameter(path="{no}/Retrieve", method="GET") @payload(request="account.number=path.no") { retrieve; }
                @parameter(path="{id}/Retrieve", method="GET") @payload(request="account.holder=path.id") { retrieve; }
                """, "declares the interface route GET {id}/Retrieve in more than one @parameter/@payload block");
        rejects("@payload(response=\"A=account.number\") { retrieve; } @payload(response=\"B=account.holder\") { retrieve; }",
                "in more than one @parameter/@payload block");
        // Same path, different method: two operations.
        var domain = compile("""
                @parameter(path="{no}", method="GET") @payload(request="account.number=path.no") { retrieve; }
                @parameter(path="{no}", method="DELETE") @payload(request="account.number=path.no") { retrieve; }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        assertEquals(2, InterfaceDeclarations.operations((SppService) domain.getSppClass("Retrieve")).size());
    }
}
