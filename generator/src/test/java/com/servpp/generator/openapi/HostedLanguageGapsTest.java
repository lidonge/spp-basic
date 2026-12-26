package com.servpp.generator.openapi;

import static org.junit.Assert.assertTrue;

import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A push group member that reads a path inside a filter (items[tag.code == input.code]), carries a DateTime field or
 * computes with a DateTime (also in a calculation it calls) is refused with a compile diagnostic that names it; the hosted unit and the push wire never fall back silently.
 * The same programs compile and run on the local target.
 */
public class HostedLanguageGapsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static String chain(Throwable failure) {
        var text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) text.append(t).append('\n');
        return text.toString();
    }

    /** Generates the hosted unit of push group Orders for the hosted-members fixture with the edits applied. */
    private String hosted(String fromSpp, String toSpp) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String file : List.of("book.spp", "book.app", "book.phy"))
            try (var input = getClass().getResourceAsStream("/hosted-members/" + file)) {
                Files.copy(input, source.resolve(file));
            }
        String spp = Files.readString(source.resolve("book.spp"));
        for (int i = 0; i < fromSpp.split("\u0000").length; i++)
            spp = replaceOnce(spp, fromSpp.split("\u0000")[i], toSpp.split("\u0000")[i]);
        Files.writeString(source.resolve("book.spp"), spp);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("book")));
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "Orders");
        return HostedPushJava.generate(inspected.get(), "Orders", group).java();
    }

    private static String replaceOnce(String text, String from, String to) {
        assertTrue(from, text.contains(from));
        return text.replace(from, to);
    }

    private String hostedBonus(String assignment) throws Exception {
        String start = "atomic calculate closeItem(Account, Queue, Input) {";
        return hosted("long due; quantum long held;\u0000long size; }\u0000" + start,
                "long due; decimal(15,2)? bonus; quantum long held;\u0000long size; decimal(15,2)? opt; }\u0000"
                        + start + "\n    " + assignment);
    }

    @Test public void optionalSelectionCannotSilentlyBecomeZeroInAPushGroup() throws Exception {
        for (String source : List.of("account.items[code == input.code].first.bonus",
                "input.size > 0 ? 1.00 : account.items[code == input.code].last.bonus")) {
            try {
                hostedBonus("input.opt = " + source + ";");
                org.junit.Assert.fail("expected a push group diagnostic for " + source);
            } catch (IllegalArgumentException e) {
                assertTrue(e.toString(), e.getMessage().startsWith("PUSH_GROUP_CODEGEN_UNSUPPORTED: push group Orders member ")
                        && e.getMessage().contains("bonus") && e.getMessage().contains("opt"));
            }
        }
    }

    @Test public void ordinarySelectionDestinationStillWorksInAPushGroup() throws Exception {
        assertTrue(hostedBonus("input.size = account.items[code == input.code].first.bonus;").contains("chain_"));
    }

    @Test public void aFilterPathInAPushGroupMemberIsADiagnostic() throws Exception {
        Throwable failure = null;
        try {
            hosted("Role Item { String code; long due; quantum long held; }\u0000Item item = account.items[code == input.code].first;\n    if (item != null) { account.items -= item;",
                    "Role Tag { String code; }\nRole Item { String code; long due; Tag tag; quantum long held; }\u0000Item item = account.items[tag.code == input.code].first;\n    if (item != null) { account.items -= item;");
        } catch (Exception | AssertionError e) { failure = e; }
        assertTrue("expected a diagnostic", failure != null);
        assertTrue(chain(failure), chain(failure).contains("tag.code") && chain(failure).contains("filter")
                && chain(failure).contains("push group"));
    }

    @Test public void aDateTimeFieldInAPushGroupMemberIsADiagnostic() throws Exception {
        Throwable failure = null;
        try {
            hosted("Role Item { String code; long due; quantum long held; }\u0000Contract Input { String code; long due; long size; }\u0000item.due = input.due;",
                    "Role Item { String code; long due; DateTime placed; quantum long held; }\u0000Contract Input { String code; long due; long size; DateTime at; }\u0000item.due = input.due;\n    item.placed = input.at;");
        } catch (Exception | AssertionError e) { failure = e; }
        assertTrue("expected a diagnostic", failure != null);
        assertTrue(chain(failure), chain(failure).contains("DateTime") && chain(failure).contains("push group"));
    }

    /**
     * A DateTime field that the member service never reads is refused too: the member participant's facts cross the push
     * wire as a whole, and a DateTime has no wire form yet.
     */
    @Test public void anUntouchedDateTimeFieldOfAPushGroupMemberIsADiagnosticToo() throws Exception {
        Throwable failure = null;
        try {
            hosted("Role Item { String code; long due; quantum long held; }",
                    "Role Item { String code; long due; DateTime placed; quantum long held; }");
        } catch (Exception | AssertionError e) { failure = e; }
        assertTrue("expected a diagnostic", failure != null);
        assertTrue(chain(failure), chain(failure).contains("Item.placed") && chain(failure).contains("DateTime")
                && chain(failure).contains("push group"));
    }

    /** A member that computes only with a DateTime literal (no DateTime fact anywhere) is refused as well. */
    @Test public void aDateTimeLiteralInAPushGroupMemberIsADiagnostic() throws Exception {
        Throwable failure = null;
        try {
            hosted("    if (item != null) { account.items -= item; queue.items -= item; }",
                    "    DateTime opened = DateTime(\"2026-12-10T10:00:00Z\");\n"
                            + "    if (item != null && opened + 1 hour > opened) { account.items -= item; queue.items -= item; }");
        } catch (Exception | AssertionError e) { failure = e; }
        assertTrue("expected a diagnostic", failure != null);
        assertTrue(chain(failure), chain(failure).contains("computes with a DateTime") && chain(failure).contains("closeItem")
                && chain(failure).contains("push group"));
    }

    /** A filter path inside a calculation that a member calls (calculate to calculate) is refused like one in the member. */
    @Test public void aFilterPathInACalledCalculationIsADiagnostic() throws Exception {
        Throwable failure = null;
        try {
            hosted("Role Item { String code; long due; quantum long held; }\u0000atomic calculate closeItem(Account, Queue, Input) {\n    Item item",
                    "Role Tag { String code; }\nRole Item { String code; long due; Tag tag; quantum long held; }\u0000"
                            + "atomic calculate pickDue(Account, Input) {\n    Item tagged = account.items[tag.code == input.code].first;\n"
                            + "    if (tagged != null) { input.due = tagged.due; }\n}\n"
                            + "atomic calculate closeItem(Account, Queue, Input) {\n    pickDue(account, input);\n    Item item");
        } catch (Exception | AssertionError e) { failure = e; }
        assertTrue("expected a diagnostic", failure != null);
        assertTrue(chain(failure), chain(failure).contains("tag.code") && chain(failure).contains("filter")
                && chain(failure).contains("push group"));
    }
}
