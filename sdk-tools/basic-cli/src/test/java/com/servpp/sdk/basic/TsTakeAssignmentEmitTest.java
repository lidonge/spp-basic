package com.servpp.sdk.basic;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Assigning a role into another through a take copies only the mapped facts; the target keeps its others (TS). */
public class TsTakeAssignmentEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void takeAssignmentIntoExistingTargetDoesNotResetUnmappedFacts() throws Exception {
        Path source = temporary.newFolder("src").toPath();
        Files.writeString(source.resolve("keep.spp"), """
                domain keep;
                Role Row short row { String name; }
                Contract Reply { String outcome; String name; }
                take Row as Reply { mapsame; }
                atomic calculate show(Row[], Reply) {
                    reply.outcome = "Found";
                    for (Row item : rows) {
                        reply = item;
                    }
                }
                Scenario go(Row[], Reply) {
                    show;
                }
                """);
        Files.writeString(source.resolve("keep.app"), """
                domain keep;
                application keepApp { environment develop { deploy keep; } }
                scope { local { show; go; } }
                """);
        Path out = temporary.getRoot().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--out", out.toString(),
                "--package", "example.client"});
        String rules = Files.readString(out.resolve("src/rules.ts"));
        assertTrue(rules, rules.contains("Object.assign(reply, "));
        assertTrue(rules, rules.contains("as Partial<model.Reply>"));
        assertFalse(rules, rules.contains("Object.assign(model.readReply({})"));
    }
}
