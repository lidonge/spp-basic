package com.servpp.lang;

import com.servpp.lang.models.DomainDeploymentValidator;
import com.servpp.lang.models.SppProject;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** claimpilot: const int DIGITS = 1_000_000; failed with "incompatible literal for constant" (digit separators are documented syntax). */
public class DigitSeparatorConstantTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void digitSeparatorsInConstantsAreAccepted() throws Exception {
        var project = new SppProject();
        var spp = temp.newFile("probe.spp").toPath();
        Files.writeString(spp, "domain probe; const int DIGITS = 1_000_000; const decimal RATE = 1_0.2_5; const int NEG = -1_000;\n"
                + "Contract Number { int value; } atomic calculate assignValue(Number) { number.value = DIGITS; }");
        new SppCompiler(spp.toFile(), project).compile();
        var errors = DomainDeploymentValidator.validate(project);
        assertTrue(errors.toString(), errors.isEmpty());
        var constants = project.getDomain("probe").getConstants();
        assertEquals("1000000", constants.get("DIGITS").getLiteral());
        assertEquals("10.25", constants.get("RATE").getLiteral());
        assertEquals("-1000", constants.get("NEG").getLiteral());
    }
}
