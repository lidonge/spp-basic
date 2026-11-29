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
    private SppDomain compile(String app) throws Exception {
        var spp = Files.createTempFile("spp-interface", ".spp");
        var appFile = Files.createTempFile("spp-interface", ".app");
        try {
            Files.writeString(spp, "domain bank; Enum Fault { NOT_FOUND, FROZEN } "
                    + "Entity Account short account { String number; String holder; } "
                    + "atomic query readAccount(Account); "
                    + "Scenario serial retrieve(Account) { readAccount(account); } "
                    + "Scenario serial close(Account) { readAccount(account); }");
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
}
