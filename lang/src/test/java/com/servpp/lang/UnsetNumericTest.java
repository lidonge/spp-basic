package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** An unset array field is an empty loop and an unset decimal field is 0 in x += y (native Java; Spring and TS already do this). */
public class UnsetNumericTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void loopOverAnArrayFieldAndCompoundOnADecimalFieldTolerateUnsetValues() throws Exception {
        var spp = temp.newFolder().toPath().resolve("gap.spp");
        Files.writeString(spp, """
                domain gap;
                Contract Bag { decimal(10,2) total; decimal(10,2)[] marks; }
                atomic calculate addUp(Bag) { for (decimal(10,2) mark : bag.marks) { bag.total += mark; } }
                """);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        SppDomain domain = project.getDomain("gap");
        var errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        var service = (SppService) domain.getSppClass("AddUp");
        service.setNumericGeneration(true);
        String code = service.getJavaStatements().stream().map(s -> s.getJavaStatement())
                .collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(code, code.contains("ParticipantCollections.iterable(Bag.getMarks())"));
        assertTrue(code, code.contains("ExactNumbers.decimal(") && code.contains("Bag.getTotal()") && !code.contains("((Bag.getTotal())).add"));
    }

    @Test public void readingAnUnsetDecimalFieldIsZeroOnListElementsAndNewRoles() throws Exception {
        var spp = temp.newFolder().toPath().resolve("gap2.spp");
        Files.writeString(spp, """
                domain gap2;
                Role Crate { String name; decimal(18,6) load; int[] placed; }
                Contract Pack { Crate[] crates; decimal(18,6) cap; boolean over; Crate pivot; int total; }
                atomic calculate checkIt(Pack) {
                    pack.pivot = new Crate();
                    for (Crate c : pack.crates) {
                        for (int k : c.placed) { pack.total += k; }
                        if (c.load + 1 > pack.cap) { pack.over = true; }
                    }
                    if (pack.pivot.load + 1 > pack.cap) { pack.over = true; }
                }
                """);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        SppDomain domain = project.getDomain("gap2");
        var errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        var service = (SppService) domain.getSppClass("CheckIt");
        service.setNumericGeneration(true);
        String code = service.getJavaStatements().stream().map(s -> s.getJavaStatement())
                .collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(code, code.contains("ExactNumbers.decimal($sppLocal_c.getLoad())") && code.contains("ExactNumbers.decimal(com.servpp.service.runtime.ParticipantPaths.required(Pack.getPivot()).getLoad())"));
        assertTrue(code, code.contains("ParticipantCollections.iterable("));
    }
}
