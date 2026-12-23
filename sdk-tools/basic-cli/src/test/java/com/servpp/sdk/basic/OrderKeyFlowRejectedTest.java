package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Programs that, compiled, would rekey a member in place and leave its ordered collection out of order: a member added
 * on a path that continues or breaks out of a loop, a whole element written through a take expression, and a
 * collection parameter replaced over elements already added. Native generation refuses each with ORDER_KEY_ASSIGNED.
 */
public class OrderKeyFlowRejectedTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String ENTRY = """
            Entity Entry { String code; long rank; }
            Contract Board short board { Entry[] entries ordered by rank; Entry[] src; Entry held; String order; }
            """;

    private void refused(String domain, String model, String services, String scenario) throws Exception {
        Path source = temporary.newFolder(domain).toPath();
        Files.writeString(source.resolve(domain + ".spp"), "domain " + domain + ";\n" + model + services + scenario + "\n");
        Files.writeString(source.resolve(domain + ".app"), "domain " + domain + ";\napplication " + domain + "App { environment testing { deploy "
                + domain + "; } }\nscope { local { run; } }\nweb { expose run; }\n");
        Path output = temporary.newFolder(domain + "-out").toPath().resolve("generated");
        // Generation is refused; the structured check names the diagnostic (the compiler worker prints, not throws, it).
        assertThrows(Exception.class, () -> Main.run(new String[]{"generate", "--source", source.toString(),
                "--output", output.toString(), "--environment", "testing"}));
        var checked = Main.run(new String[]{"check", "--source", source.toString(), "--environment", "testing", "--format", "json"});
        String messages = String.valueOf(checked.get("diagnostics"));
        assertTrue(String.valueOf(checked), messages.contains("ORDER_KEY_ASSIGNED"));
    }

    @Test public void aMemberAddedOnAPathThatContinues() throws Exception {
        refused("okcontinue", ENTRY, """
                atomic calculate fill(Board) {
                    Entry m = new Entry();
                    for (Entry x : board.src) {
                        m.rank = x.rank;
                        m.code = x.code;
                        if (x.code != "skip") { board.entries += m; continue; }
                        m = new Entry();
                    }
                }
                """, "readonly Scenario run(Board) { fill; }");
    }

    @Test public void aMemberAddedOnAPathThatBreaksOut() throws Exception {
        refused("okbreak", ENTRY, """
                atomic calculate fill(Board) {
                    Entry m = new Entry();
                    for (Entry x : board.src) {
                        if (x.code != "skip") { board.entries += m; break; }
                        m = new Entry();
                    }
                    m.rank = 9;
                }
                """, "readonly Scenario run(Board) { fill; }");
    }

    @Test public void aRemovedMemberAddedBackOnAPathThatBreaksOut() throws Exception {
        refused("okbreakback", ENTRY, """
                atomic calculate fill(Board) {
                    board.entries -= board.held;
                    for (Entry x : board.src) {
                        if (x.code != "skip") { board.entries += board.held; break; }
                        board.entries -= board.held;
                    }
                    board.held.rank = 9;
                }
                """, "readonly Scenario run(Board) { fill; }");
    }

    @Test public void aWholeElementWrittenThroughATakeExpression() throws Exception {
        refused("oktakeexpr", """
                Role Entry short entry { String code; long rank; }
                Contract Patch short patch { String code; long rank; }
                take Patch as Entry { rank = rank + 100; code = code; }
                Contract Board short board { Entry[] entries ordered by rank; String order; }
                """, """
                atomic calculate add(Board, Entry) { board.entries += entry; }
                atomic calculate remap(Entry, Patch) { entry = patch; }
                """, "readonly Scenario run(Board, Entry, Patch) { add; remap; }");
    }

    @Test public void aCollectionParameterReplacedOverMembers() throws Exception {
        refused("okcollparam", """
                Role Row short row { String code; long rank; }
                Contract Board short board { Row[] queue ordered by rank; Row[] src; String order; }
                """, """
                atomic calculate bad(Board, Row[]) {
                    for (Row x : rows) { board.queue += x; }
                    rows = board.src;
                }
                """, "readonly Scenario run(Board, Row[]) { bad; }");
    }
}
