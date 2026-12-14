package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** An enum with values read through an array element: days[i].iso, days[n].iso, and the element field of participants with the same name. */
public class EnumArrayAccessTest {
    private static final String TYPES = """
            domain weeks;
            Enum Weekday(int iso) { MON(1), TUE(2), SUN(7) }
            Role Slot { int iso; decimal(12,2) amount; }
            Contract Week { Weekday[] days; Slot[] slots; int n; int iso; boolean hit; }
            """;

    private static List<String> errors(String body) throws Exception {
        Path file = Files.createTempFile("spp-enum-array", ".spp");
        Files.writeString(file, TYPES + "atomic calculate c(Week) { " + body + " }\n");
        var errors = new ArrayList<String>();
        try {
            SppProject project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("weeks");
            domain.dealEntityToRoleMaps();
            errors.addAll(DomainDeploymentValidator.validate(project));
            errors.addAll(domain.validateAppDeclarations());
        } catch (RuntimeException e) { errors.add(String.valueOf(e.getMessage())); }
        errors.removeIf(e -> e.contains("APP quantum store"));
        return errors;
    }

    private static void accepts(String body) throws Exception { assertEquals(body, List.of(), errors(body)); }

    @Test public void aValueOfAnEnumElementAtAPosition() throws Exception {
        accepts("week.iso = week.days[0].iso;");
        accepts("week.iso = week.days[week.n].iso + week.days[week.n + 1].iso;");
        accepts("if (week.days[week.n].iso > 5) { week.hit = true; }");
    }

    @Test public void theElementFieldWinsForParticipantsWithAFieldOfThatName() throws Exception {
        accepts("week.iso = week.slots[0].iso;");
        accepts("week.iso = week.slots[week.n].iso;");
        accepts("week.n = week.slots[iso > 1].length;");
        accepts("week.iso = week.slots[iso > 1].iso.sum;");
    }

    @Test public void aMissingValueFieldIsStillAnError() throws Exception {
        var found = errors("week.iso = week.days[0].nothing;");
        assertFalse(found.toString(), found.isEmpty());
    }
}
