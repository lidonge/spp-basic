package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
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
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Quantum moves of a unit with split entry while the host runs concurrent entry: a move of an entry-shared field that
 * is not a 64-bit word on both sides nor wide on both sides at one scale (a scaled-word decimal without APP 64-bit
 * storage) gets the row-guarded atomic form next to its plain form; a shape without an atomic form is refused.
 * The OPEX v0.11 group with edited field declarations.
 */
public class HostedConcurrentEntryMovesTest {
    private static final String BALANCE = "    quantum decimal(32,14) balance;\n";
    private static final String IMPROVEMENT = "    quantum decimal(32,14) improvement;\n";
    private static final String DEFAULT = "decimal default (32,14) as long128;\n";
    /** An inline atomic form (helper forms move "source" and "target"). */
    private static final Pattern INLINE_ATOMIC = Pattern.compile("call\\.atomicTransfer\\(\\$source\\d+, ");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private String generate(String[] spp, String[] app) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String filename : List.of("opexv11.spp", "opexv11.app", "opexv11.phy"))
            try (var input = getClass().getResourceAsStream("/opex-trading-v011/" + filename)) {
                Files.copy(input, source.resolve(filename));
            }
        edit(source.resolve("opexv11.spp"), spp);
        edit(source.resolve("opexv11.app"), app);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("opexv11")));
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "OrderBook");
        return HostedPushJava.generate(inspected.get(), "OrderBook", group).java();
    }

    private static void edit(Path file, String[] pairs) throws Exception {
        String text = Files.readString(file);
        for (int i = 0; i < pairs.length; i += 2) {
            assertEquals(pairs[i], 1, text.split(Pattern.quote(pairs[i]), -1).length - 1);
            text = text.replace(pairs[i], pairs[i + 1]);
        }
        Files.writeString(file, text);
    }

    private static String[] edits(String... pairs) { return pairs; }

    private static String method(String java, String signature) {
        int start = java.indexOf(signature);
        assertTrue(signature, start >= 0);
        int end = java.indexOf("\nprivate static ", start + 1);
        return java.substring(start, end < 0 ? java.length() : end);
    }

    private static String row(String java, String type) {
        int start = java.indexOf("private static final class " + type + " ");
        assertTrue(type, start >= 0);
        int end = java.indexOf("private static final class ", start + 1);
        return java.substring(start, end < 0 ? java.length() : end);
    }

    private static int count(String text, Pattern pattern) {
        var matcher = pattern.matcher(text);
        int n = 0;
        while (matcher.find()) n++;
        return n;
    }

    private static int count(String text, String literal) { return text.split(Pattern.quote(literal), -1).length - 1; }

    private static String chain(Throwable failure) {
        var text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) text.append(t).append('\n');
        return text.toString();
    }

    /** Position.balance decimal(18,14): a scaled word moved by the fixed-point (c) form. */
    @Test public void aScaledWordMovedAtEntryHasTheAtomicFormAndItsRowTheWideForm() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n"), edits());
        assertTrue(java.contains("public boolean splitEntry(String service)"));
        assertFalse(java.contains("@@"));
        for (String entry : List.of("private static Object[] entry_recordSell(", "private static HostedPushRow laneentry_recordSell(")) {
            String body = method(java, entry);
            assertTrue(entry, body.contains("if (!call.atomicEntry()) {\n"));
            assertTrue(entry, body.contains(", 2, $target") && body.contains(", 15, $h"));
            assertTrue(entry, Pattern.compile("call\\.atomicTransfer\\(\\$source\\d+, 2, \\$target\\d+, 15, \\$h\\d+, \\$l\\d+, 18, 32, false\\);")
                    .matcher(body).find());
        }
        // every plain move of the field sits next to an atomic form: entry steps and the round (扎帐) alike
        int moves = count(java, Pattern.compile("\\$(source|target)\\d+\\.write_field_balance\\(call, "));
        assertEquals(moves, count(java, INLINE_ATOMIC));
        assertEquals(java, count(java, "if (call.atomicEntry() && true) {\ncall.atomicTransfer($source"), count(java, INLINE_ATOMIC) - count(java, "if (!call.atomicEntry()) {\n"));
        String row = row(java, "Row_Position");
        assertTrue(row, row.contains("public long wideLow(int slot) { switch (slot) {\ncase 2: { long v = field_balance; return v == HostedPushNumbers.ABSENT ? 0 : v; }"));
        assertTrue(row, row.contains("case 2: if (high == HostedPushNumbers.ABSENT_HIGH) { field_balance = HostedPushNumbers.ABSENT; return; } if (high != low >> 63"));
        assertFalse(row, row.contains("atomicWord") || row.contains("field_balance_lo") || row.contains("field_balance_hi"));
    }

    /**
     * QueueItem.improvement decimal(18,14) as well: only the round moves it, always paired with an entry-shared field
     * (market.cash, Position.balance). Its row needs the wide form too, or every such atomic move fails.
     */
    @Test public void theOtherSideOfARoundMoveOfAnEntrySharedFieldHasTheWideFormToo() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n",
                IMPROVEMENT, "    quantum decimal(18,14) improvement;\n"), edits());
        String row = row(java, "Row_QueueItem");
        assertTrue(row, row.contains("case 17: { long v = field_improvement; return v == HostedPushNumbers.ABSENT ? 0 : v; }"));
        assertTrue(java, Pattern.compile("if \\(call\\.atomicEntry\\(\\) && true\\) \\{\ncall\\.atomicTransfer\\(\\$source\\d+, 17, \\$target\\d+, 2, ")
                .matcher(java).find());
    }

    /** No APP decimal default: the moves take the decimal (d) form; the amount reaches the atomic form as two words. */
    @Test public void theDecimalMovesWithoutDefaultHaveTheAtomicFormToo() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n",
                IMPROVEMENT, "    quantum decimal(18,14) improvement;\n"), edits(DEFAULT, ""));
        assertFalse(java.contains("@@"));
        String body = method(java, "private static Object[] entry_recordSell(");
        assertTrue(body, body.contains("if (!call.atomicEntry()) {\n"));
        assertTrue(body, Pattern.compile("var (\\$move\\d+) = HostedPushNumbers\\.transferWideAmount\\(\\$amount\\d+, 14\\);\n"
                + "if \\(\\1 == null\\) throw new ArithmeticException\\(\"DECIMAL_OVERFLOW\"\\);\n").matcher(body).find());
        assertTrue(body, Pattern.compile("call\\.atomicTransfer\\(\\$source\\d+, 2, \\$target\\d+, 15, \\$move\\d+\\.high\\(\\), \\$move\\d+\\.low\\(\\), 18, 32, false\\);")
                .matcher(body).find());
        int moves = count(java, Pattern.compile("\\$(source|target)\\d+\\.write_field_(balance|improvement)\\(call, \\$(debit|credit)"))
                + count(java, Pattern.compile("call\\.beforeTransfer\\(\\$source\\d+, 17, "));
        assertEquals(java, moves, count(java, INLINE_ATOMIC));
        String row = row(java, "Row_QueueItem");
        assertTrue(row, row.contains("case 17: { long v = field_improvement; return v == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : v >> 63; }"));
    }

    /** An integer quantum field moved at entry has no atomic form: the unit is refused, never left a plain write. */
    @Test public void anIntegerQuantumFieldMovedAtEntryIsRefused() {
        var refused = assertThrows(Exception.class, () -> generate(edits(BALANCE, "    quantum long balance;\n",
                "    quantum decimal(32,14) qty;\n", "    quantum long qty;\n",
                "    quantum decimal(32,14) claim;\n", "    quantum long claim;\n",
                IMPROVEMENT, "    quantum long improvement;\n",
                "    quantum decimal(32,14) cash;\n", "    quantum long cash;\n"), edits()));
        assertTrue(chain(refused), chain(refused).contains("PUSH_GROUP_CODEGEN_UNSUPPORTED: quantum move Position.balance -> MarketAccount.cash under concurrent entry: an integer quantum field"));
    }

    /** One amount at one scale: an entry-shared move between two scales is refused. */
    @Test public void anEntrySharedMoveBetweenTwoScalesIsRefused() {
        var refused = assertThrows(Exception.class, () -> generate(edits(BALANCE, "    quantum decimal(18,10) balance;\n"), edits()));
        assertTrue(chain(refused), chain(refused).contains("PUSH_GROUP_CODEGEN_UNSUPPORTED: quantum move Position.balance -> MarketAccount.cash under concurrent entry: the two sides have different scales"));
    }
}
