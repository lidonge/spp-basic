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
 * Quantum moves of a unit with split entry while the host runs concurrent entry. SPI 2: every move is one
 * call.quantumTransfer by ordinal into the command's legs; no row form, no atomic form. Refused at generation:
 * a move between two scales, and an int or short field moved at entry of a split unit.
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

    /** No quantum move has an atomic or row form any more: SPI 2 moves by ordinal into the command's legs. */
    private static void noRowMoves(String java) {
        for (String form : List.of("atomicEntry", "atomicTransfer", "beforeTransfer", "typedTransfers()", "casWord", "creditWord"))
            assertFalse(form, java.contains(form));
    }

    private static final String WORD = " | HostedPushInvocation.WORD_POSITION";

    /** Position.balance decimal(18,14): a scaled word moved at entry is one transfer by ordinal (SPI 2). */
    @Test public void aScaledWordMovedAtEntryIsOneTransferByOrdinal() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n"), edits());
        assertTrue(java.contains("public boolean splitEntry(String service)"));
        assertFalse(java.contains("@@"));
        assertFalse("the hosted class policy refuses new ArithmeticException", java.contains("new ArithmeticException"));
        noRowMoves(java);
        for (String entry : List.of("private static Object[] entry_recordSell(", "private static HostedPushRow laneentry_recordSell(")) {
            String body = method(java, entry);
            assertTrue(entry + body, Pattern.compile("call\\.quantumTransfer\\(\\$source\\d+\\.qord_balance, \\$target\\d+\\.qord_qty, \\$h\\d+, \\$l\\d+, 18"
                    + Pattern.quote(WORD) + ", 32\\);\ncall\\.touchRow\\(\\$source\\d+\\);\ncall\\.touchRow\\(\\$target\\d+\\);").matcher(body).find());
        }
        String row = row(java, "Row_Position");
        assertTrue(row, row.contains("private int qord_balance = HostedPushRow.NO_ORDINAL;"));
        assertTrue(row, row.contains("public int quantumOrdinal(int slot) { switch (slot) {\ncase 2: return qord_balance;"));
        assertFalse(row, row.contains("field_balance") || row.contains("wideLow") || row.contains("atomicWord"));
    }

    /** QueueItem.improvement decimal(18,14) as well: its moves at the round are transfers by ordinal; its row keeps the ordinal. */
    @Test public void theOtherSideOfARoundMoveIsATransferByOrdinalToo() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n",
                IMPROVEMENT, "    quantum decimal(18,14) improvement;\n"), edits());
        noRowMoves(java);
        String row = row(java, "Row_QueueItem");
        assertTrue(row, row.contains("private int qord_improvement = HostedPushRow.NO_ORDINAL;"));
        assertFalse(row, row.contains("field_improvement"));
        assertTrue(java, Pattern.compile("call\\.quantumTransfer\\(\\$?\\w+\\.qord_improvement, \\$?\\w+\\.qord_balance, [^;]*, 18"
                + Pattern.quote(WORD) + ", 18" + Pattern.quote(WORD) + "\\);").matcher(java).find());
    }

    /** No APP decimal default: the decimal (d) form computes the amount as before and moves it by ordinal. */
    @Test public void theDecimalMovesWithoutDefaultAreTransfersByOrdinalToo() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n",
                IMPROVEMENT, "    quantum decimal(18,14) improvement;\n"), edits(DEFAULT, ""));
        assertFalse(java.contains("@@"));
        assertFalse("the hosted class policy refuses new ArithmeticException", java.contains("new ArithmeticException"));
        noRowMoves(java);
        String body = method(java, "private static Object[] entry_recordSell(");
        assertTrue(body, Pattern.compile("call\\.quantumTransfer\\(\\$source\\d+\\.qord_balance, \\$target\\d+\\.qord_qty, ").matcher(body).find());
        assertFalse(java, java.contains("write_field_balance") || java.contains("write_field_improvement"));
        assertTrue(row(java, "Row_QueueItem").contains("private int qord_improvement = HostedPushRow.NO_ORDINAL;"));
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

    private static final String[] LONG_FIELDS = {BALANCE, "    quantum long balance;\n",
            "    quantum decimal(32,14) qty;\n", "    quantum long qty;\n",
            "    quantum decimal(32,14) claim;\n", "    quantum long claim;\n",
            IMPROVEMENT, "    quantum long improvement;\n",
            "    quantum decimal(32,14) cash;\n", "    quantum long cash;\n"};

    /**
     * A {@code quantum long} field moved at entry: one transfer by ordinal of a 64-bit word
     * position of 19 digits, like every other move. Its position carries TYPE_RANGE: the host checks
     * the long range before any leg is sent, and the generated code no longer computes a side's next value.
     */
    @Test public void aLongQuantumFieldMovedAtEntryIsOneTransferByOrdinal() throws Exception {
        String java = generate(LONG_FIELDS, edits());
        assertTrue(java.contains("public boolean splitEntry(String service)"));
        assertFalse(java.contains("@@"));
        noRowMoves(java);
        String ranged = Pattern.quote(WORD + " | HostedPushInvocation.TYPE_RANGE");
        assertTrue(java, Pattern.compile("call\\.quantumTransfer\\([^;]*\\.qord_balance, [^;]*\\.qord_cash, [^;]*, 19"
                + ranged + ", 19" + ranged + "\\);").matcher(java).find());
        assertFalse("no next-value check of a long side", Pattern.compile(
                "\\.(add|subtract)\\(\\$amount\\d+\\)\\)\\.longValueExact\\(\\)").matcher(java).find());
    }

    /**
     * An int (or short) quantum field moved at entry stays refused: the space checks a 64-bit position against digits,
     * not against the int range, so the unit is refused, never left a plain write.
     */
    @Test public void anIntQuantumFieldMovedAtEntryIsRefused() {
        String[] fields = LONG_FIELDS.clone();
        for (int i = 1; i < fields.length; i += 2) fields[i] = fields[i].replace("quantum long", "quantum int");
        var refused = assertThrows(Exception.class, () -> generate(fields, edits()));
        assertTrue(chain(refused), chain(refused).contains("PUSH_GROUP_CODEGEN_UNSUPPORTED: quantum move ")
                && chain(refused).contains(" under concurrent entry: an integer quantum field cannot be checked against its type range"));
    }

    /** One amount at one scale: a move between two scales is refused at generation, split unit. */
    @Test public void anEntrySharedMoveBetweenTwoScalesIsRefused() {
        var refused = assertThrows(Exception.class, () -> generate(edits(BALANCE, "    quantum decimal(18,10) balance;\n"), edits()));
        assertTrue(chain(refused), chain(refused).contains("PUSH_GROUP_CODEGEN_UNSUPPORTED: quantum transfer Position.balance -> MarketAccount.cash: the two sides have different scales"));
    }

    /** The same refusal in a unit without split entry (every SPI 2 unit; the host check is the backstop). */
    @Test public void aMoveBetweenTwoScalesIsRefusedWithoutSplitEntryToo() {
        var refused = assertThrows(Exception.class, () -> generate("/hosted-members/", "book", "book", "Orders",
                edits("quantum long free;", "quantum decimal(18,2) free;", "quantum long held;", "quantum decimal(18,4) held;",
                        "long size;", "decimal(18,2) size;"), edits()));
        assertTrue(chain(refused), chain(refused).contains("PUSH_GROUP_CODEGEN_UNSUPPORTED: quantum transfer Account.free -> Item.held: the two sides have different scales"));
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
     * A split unit: an inline move whose two fields no entry step moves is a transfer by ordinal like every other
     * (SPI 2). Two new compact fields of the queue item, moved only by the round.
     */
    @Test public void anInlineMoveOfFieldsNoEntryStepMovesIsATransferByOrdinal() throws Exception {
        String java = generate(edits(IMPROVEMENT, IMPROVEMENT + "    quantum decimal(18,14) spareA;\n    quantum decimal(18,14) spareB;\n",
                "                    ask.qty -> bid.qty : q;\n",
                "                    ask.qty -> bid.qty : q;\n                    bid.spareA -> bid.spareB : q;\n"),
                edits("    attribute QueueItem.improvement;\n",
                        "    attribute QueueItem.improvement;\n    attribute QueueItem.spareA;\n    attribute QueueItem.spareB;\n"));
        assertTrue(java.contains("public boolean splitEntry(String service)"));
        assertFalse(java.contains("@@"));
        noRowMoves(java);
        assertTrue(java, Pattern.compile("call\\.quantumTransfer\\(\\$?\\w+\\.qord_spareA, \\$?\\w+\\.qord_spareB, [^;]*, 18"
                + Pattern.quote(WORD) + ", 18" + Pattern.quote(WORD) + "\\);").matcher(java).find());
        assertFalse(java, java.contains("write_field_spareA") || java.contains("write_field_spareB"));
    }

    /**
     * A unit without split entry, though a scheduled step follows the entry step: the entry step's inline move is a
     * transfer by ordinal, without any atomic form.
     */
    @Test public void aUnitWithoutSplitEntryMovesItsEntryStepByOrdinal() throws Exception {
        String java = generate("/hosted-members/", "book", "book", "Orders",
                edits("quantum long free;", "quantum decimal(18,2) free;", "quantum long held;", "quantum decimal(18,2) held;",
                        "long size;", "decimal(18,2) size;"), edits());
        assertFalse(java.contains("@@"));
        assertFalse(java, java.contains("splitEntry"));
        noRowMoves(java);
        assertTrue(java, java.contains("call.quantumTransfer("));
    }

    private static final String RINGS = "bind BookQueue.items : ring;\nbind MarketAccount.bids : ring;\nbind MarketAccount.asks : ring;\nbind MarketAccount.fresh : ring;\n";
    private static final String STATIC_BOOK = "bind BookQueue.items implementation \"spp.lib.MonotonicFifoRing\" { capacity: \"64\"; layoutCold: \"QueueItem.price\"; };\n"
            + "bind MarketAccount.bids implementation \"spp.lib.SteppedOrderedMap\" { step: \"0.01\"; low: \"50.00\"; slots: \"10000\"; };\n"
            + "bind MarketAccount.asks implementation \"spp.lib.SteppedOrderedMap\" { step: \"0.01\"; low: \"50.00\"; slots: \"10000\"; };\n"
            + "bind MarketAccount.fresh : ring;\n";
    private static final String WORDS = "decimal (18,10) as long;\n";

    /**
     * The static book keeps the hot fields of its items in the words of per-level rings, but a quantum field of an
     * item is not one of them since SPI 2: its ordinal sits on the item's stable row, and an entry move of a
     * scaled word of such an item is one transfer by ordinal there, with no slot word and no atomic form.
     */
    @Test public void aScaledWordOfTheStaticBookItemsMovedAtEntryIsOneTransferOnTheStableRow() throws Exception {
        String java = generate(edits(BALANCE, "    quantum decimal(18,14) balance;\n",
                "    quantum decimal(32,14) cash;\n", "    quantum decimal(18,14) cash;\n",
                "    quantum decimal(32,14) qty;\n", "    quantum decimal(18,14) qty;\n",
                "    quantum decimal(32,14) claim;\n", "    quantum decimal(18,14) claim;\n",
                IMPROVEMENT, "    quantum decimal(18,14) improvement;\n"),
                edits(WORDS, WORDS + "decimal QueueItem.budget, QueueItem.left, QueueItem.gain, QueueItem.release, OrderRequest.quantity, "
                        + "OrderRequest.budget, Market.quantityTick, Market.minOrder, Market.maxOrder, Fill.quantity, Fill.buyerFee, "
                        + "Fill.sellerFee, Remainder.quantity as long(19,10);\n", RINGS, STATIC_BOOK));
        assertFalse(java.contains("@@"));
        noRowMoves(java);
        for (String quantum : List.of("qty", "claim", "improvement"))
            assertFalse(quantum, Pattern.compile("field_" + quantum + "\\b").matcher(java).find());
        assertTrue(java, java.contains(".s().qord_qty"));
        assertTrue(java, Pattern.compile("call\\.quantumTransfer\\([^;]*\\.s\\(\\)\\.qord_\\w+, [^;]*\\);").matcher(java).find());
    }
}
