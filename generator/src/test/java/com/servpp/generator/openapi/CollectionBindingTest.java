package com.servpp.generator.openapi;

import static org.junit.Assert.*;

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

/** APP {@code bind Type.field implementation "cls" { k: "v"; }}: syntax, generated interface, and the default staying identical. */
public class CollectionBindingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String BOUND = """
            bind BookQueue.items implementation "spp.lib.MonotonicFifoRing" { capacity: "64"; };
            bind MarketAccount.bids implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
            bind MarketAccount.asks implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
            bind MarketAccount.fresh : ring;
            """;

    private Path fixture(boolean bound) throws Exception {
        Path source = Files.createDirectory(temporary.newFolder().toPath().resolve("source"));
        for (String filename : List.of("opexv11.spp", "opexv11.app", "opexv11.phy")) {
            try (var input = getClass().getResourceAsStream("/opex-trading-v011/" + filename)) {
                assertNotNull(filename, input);
                Files.copy(input, source.resolve(filename));
            }
        }
        if (bound) {
            Path app = source.resolve("opexv11.app");
            String text = Files.readString(app);
            String ring = "bind BookQueue.items : ring;\nbind MarketAccount.bids : ring;\nbind MarketAccount.asks : ring;\nbind MarketAccount.fresh : ring;\n";
            assertTrue(text.contains(ring));
            Files.writeString(app, text.replace(ring, BOUND));
        }
        return source;
    }

    private String hosted(Path source, Path output) throws Exception {
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), output.resolve("yaml").toFile(), output.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("opexv11")));
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "OrderBook");
        return HostedPushJava.generate(inspected.get(), "OrderBook", group).java();
    }

    @Test public void boundCollectionsGetAGeneratedInterfaceAndBoundHelpers() throws Exception {
        Path output = temporary.newFolder().toPath();
        hosted(tuned(true), output);
        Path collection = output.resolve("java/generated/opexv11/collection");
        String bids = Files.readString(collection.resolve("MarketAccountBidsCollection.java"));
        assertTrue(bids, bids.contains("interface MarketAccountBidsCollection extends spp.lib.SppCollection<generated.opexv11.model.BookQueue>"));
        assertTrue(bids, bids.contains("IMPLEMENTATION = \"spp.lib.SteppedOrderedMap;step=0.01;low=50.00;slots=10000\""));
        assertTrue(bids, bids.contains("UNIQUE = true"));
        assertTrue(bids, bids.contains("member.getPrice()"));
        assertTrue(Files.exists(collection.resolve("BookQueueItemsCollection.java")));
        assertTrue(Files.exists(collection.resolve("MarketAccountAsksCollection.java")));
        assertFalse("ring alias gets no interface", Files.exists(collection.resolve("MarketAccountFreshCollection.java")));
        String service = Files.readString(output.resolve("java/generated/opexv11/service/SimpleRecordBuy.java"));
        assertTrue(service.contains("ParticipantCollections.boundInsert("));
        assertTrue(service.contains("ParticipantCollections.ringInsert("));
    }

    @Test public void ringOnlyProjectGeneratesNoCollectionInterface() throws Exception {
        Path output = temporary.newFolder().toPath();
        hosted(fixture(false), output);
        assertFalse(Files.exists(output.resolve("java/generated/opexv11/collection")));
    }

    @Test public void bindingTheSameFieldTwiceIsRejected() throws Exception {
        Path source = fixture(false);
        Path app = source.resolve("opexv11.app");
        Files.writeString(app, Files.readString(app) + "bind MarketAccount.bids implementation \"spp.lib.SteppedOrderedMap\";\n");
        var failure = assertThrows(Exception.class, () -> hosted(source, temporary.newFolder().toPath()));
        assertTrue(failure.toString(), failure.toString().contains("Duplicate array implementation binding for MarketAccount.bids"));
    }

    private static final String TUNED_KEYS = """
            hosted.book.layout = static;
            hosted.book.items = BookQueue.items;
            hosted.book.band = 50.00 : 150.00;
            hosted.book.tick = 0.01;
            hosted.book.ringCapacity = 64;
            hosted.book.cold = QueueItem.price;
            """;
    private static final String TUNED_BINDINGS = """
            bind BookQueue.items implementation "spp.lib.MonotonicFifoRing" { capacity: "64"; layoutCold: "QueueItem.price"; };
            bind MarketAccount.bids implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
            bind MarketAccount.asks implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
            bind MarketAccount.fresh : ring;
            """;

    private Path tuned(boolean bindings) throws Exception {
        Path source = fixture(false);
        Path app = source.resolve("opexv11.app");
        String text = Files.readString(app);
        String ring = "bind BookQueue.items : ring;\nbind MarketAccount.bids : ring;\nbind MarketAccount.asks : ring;\nbind MarketAccount.fresh : ring;\n";
        text = text.replace("decimal (18,10) as long;\n", "decimal (18,10) as long;\ndecimal MarketAccount.cash, QueueItem.budget, QueueItem.qty, QueueItem.claim, QueueItem.improvement, OrderRequest.quantity, OrderRequest.budget, Position.balance, Market.quantityTick, Market.minOrder, Market.maxOrder, Fill.quantity, Fill.buyerFee, Fill.sellerFee, Remainder.quantity as long(19,10);\n");
        text = bindings ? text.replace(ring, TUNED_BINDINGS) : text + "\n" + TUNED_KEYS;
        Files.writeString(app, text);
        return source;
    }

    @Test public void hostedStaticBookFromBindingsEqualsTheHostedBookKeys() throws Exception {
        String keys = hosted(tuned(false), temporary.newFolder().toPath());
        String bound = hosted(tuned(true), temporary.newFolder().toPath());
        assertTrue(keys.contains("staticBook()"));
        assertEquals(keys, bound);
    }

    @Test public void bindingsPlusHostedBookKeysAreRejected() throws Exception {
        Path source = tuned(true);
        Path app = source.resolve("opexv11.app");
        Files.writeString(app, Files.readString(app) + "\nhosted.book.layout = static;\n");
        var failure = assertThrows(Exception.class, () -> hosted(source, temporary.newFolder().toPath()));
        assertTrue(failure.toString(), failure.toString().contains("cannot be combined with collection bindings"));
    }

    @Test public void laneKeysBecomeUnitMethodsAndNoOtherNamesAreEmitted() throws Exception {
        Path source = tuned(true);
        Path app = source.resolve("opexv11.app");
        Files.writeString(app, Files.readString(app)
                + "\nhosted.lanes.record = \"a,b;c\";\nhosted.lanes.acceptTime = request.t;\nhosted.lanes.acceptNumber = request.n;\n");
        String unit = hosted(source, temporary.newFolder().toPath());
        assertTrue(unit.contains("public String laneRecord() { return \"a,b;c\"; }"));
        assertTrue(unit.contains("public String laneAcceptTime() { return \"request.t\"; }"));
        assertTrue(unit.contains("public String laneAcceptNumber() { return \"request.n\"; }"));
        assertFalse(hosted(tuned(true), temporary.newFolder().toPath()).contains("laneRecord"));
    }
}
