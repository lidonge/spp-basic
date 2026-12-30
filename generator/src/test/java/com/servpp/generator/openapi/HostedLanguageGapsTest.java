package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.test.GeneratedApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
        return hosted(source(fromSpp, toSpp));
    }

    private Path source(String fromSpp, String toSpp) throws Exception {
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
        return source;
    }

    private static String hosted(Path source) throws Exception {
        Path root = source.getParent();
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

    private String numericCopies(String storage) throws Exception {
        Path source = source("long due; quantum long held;\u0000long due; long size;\u0000item.due = input.due;",
                "long due; long? optionalDue; int count; int? optionalCount; "
                        + "decimal(15,2) price; decimal(15,2)? optionalPrice; "
                        + "decimal(32,14) amount; decimal(32,14)? optionalAmount; quantum long held;\u0000"
                        + "long? due; int? count; decimal(15,2)? price; decimal(32,14) amount; long size;\u0000"
                        + """
                        item.due = input.due;
                            item.optionalDue = input.due;
                            item.count = input.count;
                            item.optionalCount = input.count;
                            item.price = input.price;
                            item.optionalPrice = input.price;
                            item.amount = input.amount;
                            item.optionalAmount = input.amount;""");
        Files.writeString(source.resolve("book.app"), "\nnullable Input.amount;\n" + storage,
                java.nio.file.StandardOpenOption.APPEND);
        return hosted(source);
    }

    @Test public void aMissingRequestNumberDefaultsOnlyInRequiredItemFields() throws Exception {
        String java = numericCopies("decimal default (32,14) as long128;");
        assertTrue(java, java.contains("call.writeField(local_item, 1, parameter_Input.field_due == null ? 0L : parameter_Input.field_due);"));
        assertTrue(java, java.contains("call.writeField(local_item, 2, parameter_Input.field_due);"));
        assertTrue(java, java.contains("call.writeField(local_item, 3, parameter_Input.field_count == null ? 0 : parameter_Input.field_count);"));
        assertTrue(java, java.contains("call.writeField(local_item, 4, parameter_Input.field_count);"));
        assertTrue(java, java.contains(" = HostedPushNumbers.zeroWord(parameter_Input.field_price);"));
        assertTrue(java, java.contains(" = parameter_Input.field_price;"));
        assertTrue(java, java.contains(" = parameter_Input.field_amount_hi;\n")
                && java.contains(" == HostedPushNumbers.ABSENT_HIGH ? 0 : parameter_Input.field_amount_lo;"));
        assertTrue(java, java.contains(" = parameter_Input.field_amount_hi; long ")
                && java.contains(" = parameter_Input.field_amount_lo;"));
    }

    @Test public void aCopyWithoutDecimalDefaultsAlsoUsesTheDestinationType() throws Exception {
        String java = numericCopies("");
        assertTrue(java, java.contains("HostedPushNumbers.zeroWord(parameter_Input.field_price)"));
        assertTrue(java, java.contains("HostedPushNumbers.zeroWideHigh(parameter_Input.field_amount_hi)"));
        assertTrue(java, java.contains("write_field_optionalPrice(call, HostedPushNumbers.fitWord(parameter_Input.field_price,"));
        assertTrue(java, java.contains("write_field_optionalAmount(call, HostedPushNumbers.checkStoredWideHigh(parameter_Input.field_amount_hi,"));
    }

    private String localCopies(String storage, boolean reassign) throws Exception {
        String copies = reassign ? """
                long d = 1; d = input.due;
                int n = 1; n = input.count;
                decimal(15,2) p = 1; p = input.price;
                decimal(32,14) a = 1; a = input.amount;
                decimal(17,4) scaled = 1; scaled = input.price;
                """ : """
                long d = input.due;
                int n = input.count;
                decimal(15,2) p = input.price;
                decimal(32,14) a = input.amount;
                decimal(17,4) scaled = input.price;
                """;
        copies += """
                item.due = d;
                item.count = n;
                item.price = p;
                item.amount = a;
                item.scaled = scaled;
                item.optionalPrice = p;
                item.original = input.price;""";
        Path source = source("long due; quantum long held;\u0000long due; long size;\u0000item.due = input.due;",
                "long due; int count; decimal(15,2) price; decimal(32,14) amount; decimal(17,4) scaled; "
                        + "decimal(15,2)? optionalPrice; decimal(15,2)? original; quantum long held;\u0000"
                        + "long? due; int? count; decimal(15,2)? price; decimal(32,14) amount; long size;\u0000"
                        + copies);
        Files.writeString(source.resolve("book.app"), "\nnullable Input.amount;\n" + storage,
                java.nio.file.StandardOpenOption.APPEND);
        return hosted(source);
    }

    @Test public void aPlainLocalDefaultsMissingNumbersOnDeclarationAndAssignment() throws Exception {
        for (boolean reassign : List.of(false, true)) {
            String java = localCopies("", reassign);
            assertTrue(java, java.contains("HostedPushNumbers.zero(HostedPushNumbers.decimal(parameter_Input.field_due), 0)"));
            assertTrue(java, java.contains("HostedPushNumbers.zero(HostedPushNumbers.decimal(parameter_Input.field_count), 0)"));
            assertTrue(java, java.contains("HostedPushNumbers.zeroWord(parameter_Input.field_price)"));
            assertTrue(java, java.contains("HostedPushNumbers.zero(HostedPushNumbers.decimal(parameter_Input.field_amount_hi, "
                    + "parameter_Input.field_amount_lo, 14), 14)"));
            assertTrue(java, java.contains("HostedPushNumbers.zeroWord(HostedPushNumbers.rescaleWord(parameter_Input.field_price, 100L))"));
        }
    }

    @Test public void fixedLocalsDefaultMissingWordsBeforeTheyAreCopied() throws Exception {
        for (boolean reassign : List.of(false, true)) {
            String java = localCopies("decimal default (32,14) as long128;", reassign);
            assertTrue(java, java.contains(" = parameter_Input.field_amount_hi;\n")
                    && java.contains(" == HostedPushNumbers.ABSENT_HIGH ? 0 : parameter_Input.field_amount_lo;"));
            assertTrue(java, java.contains("HostedPushNumbers.zeroWord(parameter_Input.field_price)"));
            assertTrue(java, java.contains(" == null ? 0L : parameter_Input.field_due.longValue()"));
            assertTrue(java, java.contains(" == null ? 0L : parameter_Input.field_count.longValue()"));
        }
    }

    @Test public void aWordLocalDefaultsBeforeThePrecisionCheck() throws Exception {
        String storage = "decimal default (18,2) as long;\ndecimal Input.price, Item.price as long(15,2);";
        String java = localCopies(storage, true);
        assertTrue(java, java.contains("local_p = HostedPushNumbers.fitWord("
                + "HostedPushNumbers.zeroWord(parameter_Input.field_price),"));
    }

    @Test public void aConditionalCopyWithDecimalMathUsesTheFixedPointMathPath() throws Exception {
        Path source = source("long due; quantum long held;\u0000long due; long size;\u0000item.due = input.due;",
                "long due; decimal(15,2) price; quantum long held;\u0000"
                        + "long due; decimal(15,2)? price; long size;\u0000"
                        + "item.price = input.size > 0 ? input.price : input.price ^ 3;");
        Files.writeString(source.resolve("book.app"), "\ndecimal default (32,14) as long128;",
                java.nio.file.StandardOpenOption.APPEND);
        String java = hosted(source);
        assertTrue(java, java.contains("com.servpp.calc.CalcNumbers.storage(")
                && java.contains("com.servpp.calc.CalcNumbers.binary(\"^\", HostedPushNumbers.zero("));
        // the whole conditional is zeroed as one copy, not only the operand of the power
        assertTrue(java, java.contains("CalcNumbers.storage(HostedPushNumbers.zero("));
    }

    @Test public void anEmptySelectionHasTheSameValueLocallyAndInThePushGroup() throws Exception {
        String start = "atomic calculate closeItem(Account, Queue, Input) {";
        Path source = source("long due; quantum long held;\u0000long size; }\u0000" + start,
                "long due; decimal(15,2)? bonus; quantum long held;\u0000"
                        + "long size; decimal(15,2)? opt; decimal(15,2)? lastBonus; boolean missing; boolean zero; }\u0000"
                        + start + """

                            input.opt = account.items[code == input.code].first.bonus;
                            input.lastBonus = input.size > 0 ? 1.00 : account.items[code == input.code].last.bonus;
                            input.missing = input.opt == null;
                            input.zero = account.items[code == input.code].first.bonus == 0;
                            input.due = account.items[code == input.code].last.bonus;
                        """);
        Path app = source.resolve("book.app");
        String withPush = Files.readString(app);
        Files.writeString(app, withPush.replace("push group Orders services place, release, closeItem;", ""));
        Path root = source.getParent();
        GeneratedDatabaseFixture.run(root, source, "book", LocalSelection.class, "");
        String local = Files.readString(root.resolve("runtime.log")).lines()
                .filter(line -> line.startsWith("RESULT ")).findFirst().orElseThrow();
        assertEquals("RESULT null null true true 0", local);

        Files.writeString(app, withPush);
        String java = hosted(source);
        assertTrue(java, java.contains("parameter_Input.write_field_opt(call, HostedPushNumbers.word(HostedPushNumbers.decimal(chain_"));
        assertTrue(java, java.lines().anyMatch(line -> line.contains("parameter_Input.write_field_lastBonus(call,")
                && line.contains(" : chain_") && !line.contains("zero(chain_")));
        assertTrue(java, java.lines().anyMatch(line -> line.contains("HostedPushNumbers.zero(chain_")
                && line.contains(".compareTo(") && line.endsWith(" == 0));")));
        assertTrue(java, java.contains("return element == null ? null : HostedPushNumbers.decimal(element.field_bonus, 2);"));
        assertTrue(java, java.contains("Objects.equals(HostedPushNumbers.decimal(parameter_Input.field_opt, 2), null)"));
        assertTrue(java, java.contains("HostedPushNumbers.decimal(HostedPushNumbers.zero(chain_"));
    }

    public static class LocalSelection {
        public static void main(String[] args) throws Exception {
            var mapper = new ObjectMapper().findAndRegisterModules();
            var ds = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1", null, null);
            var runtime = GeneratedApp.boot(ds, mapper).installOnlyApplication();
            var request = mapper.convertValue(Map.of("account", Map.of("id", "a", "items", List.of(Map.of("code", "other"))),
                    "queue", Map.of("id", "q"), "input", Map.of("code", "missing", "opt", 9, "lastBonus", 9, "due", 9)),
                    Class.forName("generated.book.model.CloseItemRequest"));
            runtime.invokeAtomic("book.closeItem", request);
            var result = mapper.valueToTree(request).get("input");
            System.out.println("RESULT " + result.get("opt") + " " + result.get("lastBonus") + " "
                    + result.get("missing") + " " + result.get("zero") + " " + result.get("due"));
        }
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
