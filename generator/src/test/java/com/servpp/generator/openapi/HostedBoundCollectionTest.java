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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import spp.lib.AbstractJournaledCollection;

/**
 * A collection bound to an implementation class reaches the hosted unit (the default ring and the hot-book classes are
 * unchanged); a binding the hosted unit cannot use is a compile error, not a silent default.
 */
public class HostedBoundCollectionTest {
    /** A bound class the host can use: it implements SppCollection and is not a hot-book class. */
    public static final class Sorted<E> extends AbstractJournaledCollection<E> {
        private final ArrayList<E> members = new ArrayList<>();
        @Override public void configure(Map<String, String> params) {
            if (params.containsKey("bad")) throw new IllegalArgumentException("bad parameter");
        }
        @Override public int size() { return members.size(); }
        @Override public E get(int index) { return members.get(index); }
        @Override protected int doInsert(E element, Function<E, ?> key, boolean unique) { members.add(element); return members.size() - 1; }
        @Override protected int doRetire(Object element) { return members.remove(element) ? 0 : -1; }
        @Override protected void undoInsert(E element, int token) { members.remove(element); }
        @Override protected void undoRetire(E element, int token) { members.add(element); }
        @Override protected AbstractJournaledCollection<E> emptyLike() { return new Sorted<>(); }
    }

    /** Not a collection at all. */
    public static final class NotACollection { }

    private static final String CLASS = Sorted.class.getName();
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private String generate(String binding, String extraApp) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String filename : List.of("opexv11.spp", "opexv11.app", "opexv11.phy"))
            try (var input = getClass().getResourceAsStream("/opex-trading-v011/" + filename)) {
                Files.copy(input, source.resolve(filename));
            }
        Path app = source.resolve("opexv11.app");
        String text = Files.readString(app);
        if (binding != null)
            text = text.replace("bind MarketAccount.bids : ring;\nbind MarketAccount.asks : ring;\n", binding + "\n");
        Files.writeString(app, text + "\n" + extraApp);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("opexv11")));
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "OrderBook");
        return HostedPushJava.generate(inspected.get(), "OrderBook", group).java();
    }

    @Test public void keyedOwnerOfQuantumMembersStaysResidentWithoutScalarPositions() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String file : List.of("book.spp", "book.app", "book.phy"))
            try (var input = getClass().getResourceAsStream("/hosted-members/" + file)) {
                Files.copy(input, source.resolve(file));
            }
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("book")));
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "Orders");
        for (String name : List.of("place", "release")) {
            var inputs = CalcTree.map(CalcTree.map(group, "services"), name).get("inputs").toString();
            assertTrue(inputs, inputs.contains("path=Queue.id"));
            assertFalse(inputs, inputs.contains("path=Queue.items"));
        }
        String unit = HostedPushJava.generate(inspected.get(), "Orders", group).java();
        assertTrue(unit.contains("HostedPushNumbers.zero(HostedPushNumbers.decimal("));
        // a quantum long side carries TYPE_RANGE and the generated code no longer computes its next value
        assertTrue(unit, unit.contains("19 | HostedPushInvocation.WORD_POSITION | HostedPushInvocation.TYPE_RANGE"));
        assertFalse("no next-value check of a long side", java.util.regex.Pattern.compile(
                "\\.(add|subtract)\\(\\$amount\\d+\\)\\)\\.longValueExact\\(\\)").matcher(unit).find());
    }

    private static String chain(Throwable failure) {
        var text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) text.append(t).append('\n');
        return text.toString();
    }

    @Test public void theBoundClassReachesTheHostedUnit() throws Exception {
        String java = generate("bind MarketAccount.bids, MarketAccount.asks implementation \"" + CLASS + "\" { size: \"4\"; };", "");
        assertTrue(java, java.contains("public String collectionBinding(String type, String field) {"));
        assertTrue(java, java.contains("if (\"MarketAccount\".equals(type) && \"bids\".equals(field)) return \"" + CLASS + ";size=4\";"));
        assertTrue(java, java.contains("if (\"MarketAccount\".equals(type) && \"asks\".equals(field)) return \"" + CLASS + ";size=4\";"));
        assertTrue(java, java.contains("public boolean fastStorage() { return false; }"));
    }

    @Test public void theDefaultRingDeclaresNoBinding() throws Exception {
        String java = generate(null, "");
        assertFalse(java, java.contains("collectionBinding"));
        assertTrue(java, java.contains("public boolean fastStorage() { return true; }"));
    }

    @Test public void aClassThatIsNotACollectionOrIsMissingIsRejectedAtCompileTime() throws Exception {
        var wrong = assertThrows(Exception.class, () -> generate("bind MarketAccount.bids implementation \"" + NotACollection.class.getName() + "\" { };", ""));
        assertTrue(chain(wrong), chain(wrong).contains("PUSH_COLLECTION_BINDING_UNSUPPORTED") && chain(wrong).contains("does not implement spp.lib.SppCollection"));
        var missing = assertThrows(Exception.class, () -> generate("bind MarketAccount.bids implementation \"no.such.Collection\" { };", ""));
        assertTrue(chain(missing), chain(missing).contains("not on the compiler classpath"));
        var parameters = assertThrows(Exception.class, () -> generate("bind MarketAccount.bids implementation \"" + CLASS + "\" { bad: \"1\"; };", ""));
        assertTrue(chain(parameters), chain(parameters).contains("bad parameter"));
    }

    @Test public void aBindingThatNeedsTheFastEngineIsRejected() throws Exception {
        String longs = "decimal MarketAccount.cash, QueueItem.budget, QueueItem.left, QueueItem.gain, QueueItem.release, QueueItem.qty, QueueItem.claim, QueueItem.improvement, OrderRequest.quantity, OrderRequest.budget, Position.balance, Market.quantityTick, Market.minOrder, Market.maxOrder, Fill.quantity, Fill.buyerFee, Fill.sellerFee, Remainder.quantity as long(19,10);\n";
        var failure = assertThrows(Exception.class, () -> generate(
                "bind MarketAccount.bids, MarketAccount.asks implementation \"" + CLASS + "\" { };", longs + "hosted.atomic.typedTransfers = true;\n"));
        assertTrue(chain(failure), chain(failure).contains("hosted.atomic.typedTransfers = true needs the host's fast engine"));
    }
}
