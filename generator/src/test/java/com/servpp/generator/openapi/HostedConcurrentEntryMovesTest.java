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
        return generate("/opex-trading-v011/", "opexv11", "opexv11", "OrderBook", spp, app);
    }

    /** The unit of one group of a test program in the resources (files {@code <stem>.spp/.app/.phy}), with text edits. */
    private String generate(String directory, String stem, String domain, String group, String[] spp, String[] app) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String suffix : List.of(".spp", ".app", ".phy"))
            try (var input = getClass().getResourceAsStream(directory + stem + suffix)) {
                Files.copy(input, source.resolve(stem + suffix));
            }
        edit(source.resolve(stem + ".spp"), spp);
        edit(source.resolve(stem + ".app"), app);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain(domain)));
        var groups = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), group);
        return HostedPushJava.generate(inspected.get(), group, groups).java();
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
        assertFalse("the hosted class policy refuses new ArithmeticException", java.contains("new ArithmeticException"));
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
        assertTrue(row, row.contains("case 2: field_balance = HostedPushNumbers.narrowWord(high, low, Long.MAX_VALUE); return;"));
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

    /** No APP decimal default: the moves take the decimal (d) form; the amount reaches the atomic form as one word. */
    @Test public void theDecimalMovesWithoutDefaultHaveTheAtomicFormToo() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n",
                IMPROVEMENT, "    quantum decimal(18,14) improvement;\n"), edits(DEFAULT, ""));
        assertFalse(java.contains("@@"));
        assertFalse("the hosted class policy refuses new ArithmeticException", java.contains("new ArithmeticException"));
        String body = method(java, "private static Object[] entry_recordSell(");
        assertTrue(body, body.contains("if (!call.atomicEntry()) {\n"));
        assertTrue(body, Pattern.compile("long (\\$move\\d+) = HostedPushNumbers\\.amountWord\\(\\$amount\\d+, 14\\);\n"
                + "call\\.atomicTransfer\\(\\$source\\d+, 2, \\$target\\d+, 15, \\1 >> 63, \\1, 18, 32, false\\);").matcher(body).find());
        int moves = count(java, Pattern.compile("\\$(source|target)\\d+\\.write_field_(balance|improvement)\\(call, \\$(debit|credit)"))
                + count(java, Pattern.compile("call\\.beforeTransfer\\(\\$source\\d+, 17, "));
        assertEquals(java, moves, count(java, INLINE_ATOMIC));
        String row = row(java, "Row_QueueItem");
        assertTrue(row, row.contains("case 17: { long v = field_improvement; return v == HostedPushNumbers.ABSENT ? HostedPushNumbers.ABSENT_HIGH : v >> 63; }"));
    }

    @Test public void wideSumsUseTheLargerDisplayScaleWithoutDuplicatingTheOperands() throws Exception {
        String fee = "decimal feeFromCash = fill.sellerFee - feeFromClaim;";
        String nested = "feeFromClaim";
        for (int i = 0; i < 6; i++) nested = "(" + nested + " * 1 + fill.sellerFee - feeFromClaim)";
        String java = generate(edits(fee, """
                decimal leftLarger = askNotional + fill.sellerFee;
                decimal rightLarger = fill.sellerFee - askNotional;
                decimal equalScales = fill.sellerFee + fill.buyerFee;
                decimal nested = %s;
                %s""".formatted(nested, fee)), edits(DEFAULT, ""));
        assertFalse(java.contains("Math.max("));
        assertFalse(java.contains("ArithmeticException | NullPointerException"));
        for (String name : List.of("leftLarger", "rightLarger", "equalScales")) {
            assertTrue(name, java.contains("long local_" + name + "_hi"));
            assertFalse("literal scales fold at generation time", java.contains("local_" + name + "_scale"));
        }
        assertTrue(java.contains(" ? 14 : 24)"));
        assertTrue(Pattern.compile("int (\\$scaleLeft\\d+) = 14;\\nint (\\$scaleRight\\d+) = local_feeFromClaim_scale;\\n"
                + "HostedPushNumbers.checkLocalWide[^\\n]+\\nlocal_feeFromCash_scale = \\(\\1 >= \\2 \\? \\1 : \\2\\);").matcher(java).find());
        int start = java.indexOf("BigDecimal local_nested =");
        assertTrue(start >= 0);
        String calculation = java.substring(start, java.indexOf("HostedPushNumbers.checkLocalWide", start));
        assertEquals(12, count(calculation, "int $scaleLeft"));
        assertEquals(12, count(calculation, "int $scaleRight"));
        assertEquals(7, count(calculation, "local_feeFromClaim_scale"));
        assertTrue("linear size per multiply/add/subtract", calculation.length() < 6 * 2000);
    }

    @Test public void decimalReadsDefaultOnlyNonNullableValues() throws Exception {
        String condition = "incoming.release > 0 && incoming.side";
        String java = generate(edits(condition, "0 < incoming.release && incoming.side",
                "decimal(18,0) doneAt;", "decimal(18,0)? doneAt;",
                "bid.doneAt == k + 1", "bid.doneAt != null && bid.doneAt == k + 1",
                "item.side = OrderSide.BUY;", "if (request.budget == null) { item.side = OrderSide.BUY; }"),
                edits(DEFAULT, ""));
        String release = "HostedPushNumbers.zero(HostedPushNumbers.decimal(local_incoming.field_release_hi, "
                + "local_incoming.field_release_lo, 14), 14)";
        assertTrue(java.contains("(" + release + ").compareTo($decimal0)"));
        assertTrue(java.contains("($decimal0).compareTo(" + release + ")"));
        assertTrue(java.contains("!Objects.equals(HostedPushNumbers.decimal(local_bid.field_doneAt, 0), null)"));
        assertTrue(java.contains("Objects.equals(HostedPushNumbers.decimal(parameter_request.field_budget_hi, "
                + "parameter_request.field_budget_lo, 14), null)"));
        assertTrue(java.contains("HostedPushNumbers.zero(HostedPushNumbers.decimal(local_fill.field_price, 10), 10)"));
        assertTrue(row(java, "Row_QueueItem").contains("return HostedPushNumbers.decimal(this.field_release_hi, "
                + "this.field_release_lo, 14);"));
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

    // ---- loop bodies: the move marks are not generated text ----

    private static final String CAPS_FILLER = "        if (!p.skip && p.take > 0) { account.free -> account.used : p.take; }\n";
    private static final String BODY_OPEN = "for (Row_Plan local_p : $items0) {\n";

    private String capsUnit(int filler) throws Exception {
        return generate("/hosted-array-params/", "caps", "caps", "Spend",
                edits(CAPS_FILLER, "        long pad" + "x".repeat(filler) + " = p.take;\n"), edits());
    }

    /**
     * A loop body of one move (the d form, marked while the unit is generated) is extracted into a method once its
     * generated text reaches 1200 characters. The marks come out of the text, so they must not count: the longest body
     * that stays in the method is exactly 1199 characters long. A body of a few characters more is extracted.
     */
    @Test public void aLoopBodyIsMeasuredWithoutTheMoveMarks() throws Exception {
        int low = 0, high = 2000;   // the filler name grows the body one character at a time
        assertTrue(capsUnit(high).contains("private static int body_"));
        assertFalse(capsUnit(low).contains("private static int body_"));
        while (low + 1 < high) {
            int middle = (low + high) / 2;
            if (capsUnit(middle).contains("private static int body_")) high = middle; else low = middle;
        }
        String inline = capsUnit(low);
        assertFalse(inline.contains("private static int body_"));
        int start = inline.indexOf(BODY_OPEN) + BODY_OPEN.length();
        int end = inline.indexOf("} }\nif (((long) (parameter_plans", start);
        assertTrue(start > BODY_OPEN.length() && end > start);
        assertEquals(1199, end - start);
    }

    // ---- what stays as it was ----

    /**
     * A split unit: an inline move whose two fields no entry step moves keeps its plain form, next to the atomic forms
     * of the moves that do share fields. Two new compact fields of the queue item, moved only by the round.
     */
    @Test public void anInlineMoveOfFieldsNoEntryStepMovesHasNoAtomicForm() throws Exception {
        String java = generate(edits(IMPROVEMENT, IMPROVEMENT + "    quantum decimal(18,14) spareA;\n    quantum decimal(18,14) spareB;\n",
                "                    ask.qty -> bid.qty : q;\n",
                "                    ask.qty -> bid.qty : q;\n                    bid.spareA -> bid.spareB : q;\n"),
                edits("    attribute QueueItem.improvement;\n",
                        "    attribute QueueItem.improvement;\n    attribute QueueItem.spareA;\n    attribute QueueItem.spareB;\n"));
        assertTrue(java.contains("public boolean splitEntry(String service)"));
        assertFalse(java.contains("@@"));
        assertTrue(java, java.contains("call.atomicTransfer("));   // the moves of the entry-shared fields have theirs
        assertTrue(java, java.contains(".write_field_spareA(call, HostedPushNumbers.narrowWord("));
        assertTrue(java, java.contains(".write_field_spareB(call, HostedPushNumbers.narrowWord("));
        assertFalse(java, Pattern.compile("atomicTransfer\\(\\$\\w+, (18|19), |atomicTransfer\\(\\$\\w+, \\d+, \\$\\w+, (18|19), ").matcher(java).find());
    }

    /**
     * A unit without split entry, though a scheduled step follows the entry step: nothing runs concurrently with the
     * entry thread, so the entry step's inline move is generated as before, without any atomic form.
     */
    @Test public void aUnitWithoutSplitEntryKeepsTheInlineMovesOfItsEntryStepAsTheyWere() throws Exception {
        String java = generate("/hosted-members/", "book", "book", "Orders",
                edits("quantum long free;", "quantum decimal(18,2) free;", "quantum long held;", "quantum decimal(18,2) held;",
                        "long size;", "decimal(18,2) size;"), edits());
        assertFalse(java.contains("@@"));
        assertFalse(java, java.contains("splitEntry"));
        assertFalse(java, java.contains("atomicEntry"));
        assertFalse(java, java.contains("atomicTransfer"));
        assertTrue(java, java.contains("call.beforeTransfer("));
    }

    private static final String RINGS = "bind BookQueue.items : ring;\nbind MarketAccount.bids : ring;\nbind MarketAccount.asks : ring;\nbind MarketAccount.fresh : ring;\n";
    private static final String STATIC_BOOK = "bind BookQueue.items implementation \"spp.lib.MonotonicFifoRing\" { capacity: \"64\"; layoutCold: \"QueueItem.price\"; };\n"
            + "bind MarketAccount.bids implementation \"spp.lib.SteppedOrderedMap\" { step: \"0.01\"; low: \"50.00\"; slots: \"10000\"; };\n"
            + "bind MarketAccount.asks implementation \"spp.lib.SteppedOrderedMap\" { step: \"0.01\"; low: \"50.00\"; slots: \"10000\"; };\n"
            + "bind MarketAccount.fresh : ring;\n";
    private static final String WORDS = "decimal (18,10) as long;\n";

    /**
     * The static book keeps the hot fields of its items in the words of per-level rings, and the host reaches an item
     * there through a cursor that moves over the slots: no row object of its own for the row guard of a scaled word.
     * A scaled-word quantum field of such an item that an entry step shares is refused, not given a wide form.
     */
    @Test public void aScaledWordOfTheStaticBookItemsMovedAtEntryIsRefused() {
        var refused = assertThrows(Exception.class, () -> generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n",
                "    quantum decimal(32,14) cash;\n", "    quantum decimal(18,14) cash;\n",
                "    quantum decimal(32,14) qty;\n", "    quantum decimal(18,14) qty;\n",
                "    quantum decimal(32,14) claim;\n", "    quantum decimal(18,14) claim;\n",
                IMPROVEMENT, "    quantum decimal(18,14) improvement;\n"),
                edits(WORDS, WORDS + "decimal QueueItem.budget, QueueItem.left, QueueItem.gain, QueueItem.release, OrderRequest.quantity, "
                        + "OrderRequest.budget, Market.quantityTick, Market.minOrder, Market.maxOrder, Fill.quantity, Fill.buyerFee, "
                        + "Fill.sellerFee, Remainder.quantity as long(19,10);\n", RINGS, STATIC_BOOK)));
        assertTrue(chain(refused), chain(refused).contains("PUSH_GROUP_CODEGEN_UNSUPPORTED: quantum move "));
        assertTrue(chain(refused), chain(refused).contains(" under concurrent entry: ") && chain(refused)
                .contains(" is held in the static book's slot rows, which have no row-guarded wide form"));
    }
}
