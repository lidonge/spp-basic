package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.ApiRejections;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/** The OpenAPI candidates of a rejection the APP does not map: the name rules, else 400 (like the runtime tables). */
public class ApiRejectionsDefaultStatusTest {
    private static SppService place() throws Exception {
        var spp = Files.createTempFile("spp-status", ".spp");
        try {
            Files.writeString(spp, "domain bank; Enum Rej { LIMIT_EXCEEDED, ROW_NOT_FOUND, ROW_ALREADY_EXISTS, INVALID_AMOUNT } "
                    + "Contract Row short row { String mode; } "
                    + "atomic check gate(Row) { require(row.mode != \"a\", Rej.LIMIT_EXCEEDED); require(row.mode != \"b\", Rej.ROW_NOT_FOUND); "
                    + "require(row.mode != \"c\", Rej.ROW_ALREADY_EXISTS); require(row.mode != \"d\", Rej.INVALID_AMOUNT); } "
                    + "Scenario place(Row) { gate(row); }");
            var project = new SppProject();
            new SppCompiler(spp.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("bank");
            return (SppService) domain.getSppClass("Place");
        } finally {
            Files.deleteIfExists(spp);
        }
    }

    @Test public void anUnmappedRejectionIsListedUnder400AndTheNameRulesStay() throws Exception {
        var responses = ApiRejections.responses(place(), Map.of(), null);
        assertEquals(Set.of("LIMIT_EXCEEDED", "INVALID_AMOUNT"), responses.get(400));
        assertEquals(Set.of("ROW_NOT_FOUND"), responses.get(404));
        assertEquals(Set.of("ROW_ALREADY_EXISTS"), responses.get(409));
        assertFalse(responses.toString(), responses.containsKey(422));
    }

    @Test public void aDeclaredStatusAndTheFallbackStillWin() throws Exception {
        var responses = ApiRejections.responses(place(), Map.of("LIMIT_EXCEEDED", 403), 410);
        assertEquals(Set.of("LIMIT_EXCEEDED"), responses.get(403));
        assertEquals(Set.of("ROW_NOT_FOUND", "ROW_ALREADY_EXISTS", "INVALID_AMOUNT"), responses.get(410));
        assertFalse(responses.toString(), responses.containsKey(422));
    }
}
