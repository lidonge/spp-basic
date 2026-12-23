package com.servpp.sdk.basic;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The nested request records of one controller never share a name. */
public class SpringRecordNamesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void aFieldAndAParticipantThatWantTheSameRecordNameBothCompile() throws Exception {
        Path source = temporary.newFolder("tally").toPath();
        // cart.lines and the participant cartLines both want TallyCartRequestCartLines.
        Files.writeString(source.resolve("tally.spp"), """
                domain tally;
                Role Item short item, items { String code; }
                Role Cart short cart { String owner; Item[] lines; }
                Role CartLine short cartLine, cartLines { String code; int quantity; }
                Contract Tally short tally { int total; }
                atomic calculate count(Tally, Cart, CartLine[]) {
                    tally.total = cart.lines.length + cartLines.length;
                }
                Scenario tallyCart(Tally, Cart, CartLine[]) { count; }
                """);
        Files.writeString(source.resolve("tally.app"), """
                domain tally;
                application tallyApp { environment develop { deploy tally; } }
                scope { local { tallyCart; } }
                web { expose tallyCart; }
                """);
        Path output = temporary.getRoot().toPath().resolve("tally-out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        String controller = Files.readString(output.resolve(
                "src/main/java/com/servpp/generated/tally/TallyCartController.java"));
        var declared = Pattern.compile("public record (\\w+)\\(").matcher(controller);
        var names = new java.util.ArrayList<String>();
        while (declared.find()) names.add(declared.group(1));
        assertEquals(controller, names.size(), new java.util.HashSet<>(names).size());
        assertTrue(controller, names.contains("TallyCartRequestCartLines"));
        assertTrue(controller, names.contains("TallyCartRequestCartLines2"));
        // The cart's lines are Items (code only); the participant's lines are CartLines (code and quantity).
        assertTrue(controller, controller.contains("TallyCartRequestCartLines2> cartLines")
                || controller.contains("java.util.List<TallyCartRequestCartLines2> cartLines"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }
}
