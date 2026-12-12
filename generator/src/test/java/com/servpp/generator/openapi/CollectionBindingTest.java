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

    @Test public void unboundHostedKeysAndGeneralRingCanBeConfiguredIndependently() throws Exception {
        Path source = fixture(false);
        Path app = source.resolve("opexv11.app");
        String original = Files.readString(app);
        String unbound = original.replace("bind BookQueue.items : ring;\n", "");
        Files.writeString(app, unbound);
        String generated = hosted(source, temporary.newFolder().toPath());
        assertTrue(generated.contains("HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, false)"));
        Files.writeString(app, unbound + "\nhosted.collection.wordKeys = false;\n");
        generated = hosted(source, temporary.newFolder().toPath());
        assertFalse(generated.contains("HostedPushNumbers.integerWord(local_item.field_acceptNo), 0, false, false)"));
        Files.writeString(app, unbound + "\nbind BookQueue.items implementation \"spp.lib.GeneralRing\" { reuseSlots: \"false\"; };\n");
        generated = hosted(source, temporary.newFolder().toPath());
        String level = generated.substring(generated.indexOf("class Row_BookQueue"), generated.indexOf("class Row_QueueItem"));
        assertFalse(level.substring(level.indexOf("boolean reuseCollectionSlots")).split("}", 2)[0].contains("return true;"));
    }

    @Test public void bindingTheSameFieldTwiceIsRejected() throws Exception {
        Path source = fixture(false);
        Path app = source.resolve("opexv11.app");
        Files.writeString(app, Files.readString(app) + "bind MarketAccount.bids implementation \"spp.lib.SteppedOrderedMap\";\n");
        var failure = assertThrows(Exception.class, () -> hosted(source, temporary.newFolder().toPath()));
        assertTrue(failure.toString(), failure.toString().contains("Duplicate array implementation binding for MarketAccount.bids"));
    }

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
        text = bindings ? text.replace(ring, TUNED_BINDINGS) : text;
        Files.writeString(app, text);
        return source;
    }

    @Test public void hostedStaticBookComesFromBindings() throws Exception {
        String bound = hosted(tuned(true), temporary.newFolder().toPath());
        assertTrue(bound.contains("staticLadder()"));
    }

    @Test public void hostedBookKeysAreRejectedWithOrWithoutBindings() throws Exception {
        for (boolean bindings : new boolean[]{true, false}) {
            Path source = tuned(bindings);
            Path app = source.resolve("opexv11.app");
            Files.writeString(app, Files.readString(app) + "\nhosted.book.layout = static;\n");
            var failure = assertThrows(Exception.class, () -> hosted(source, temporary.newFolder().toPath()));
            assertTrue(failure.toString(), failure.toString().contains("is no longer a key"));
        }
    }

    private static final String ROWS =
            "bind Position rows implementation \"spp.lib.LongColumnStore\" { columns: \"balance\"; capacity: \"65536\"; };";

    @Test public void rowBindingInstantiatesTheSelectedStore() throws Exception {
        Path source = tuned(false);
        Path app = source.resolve("opexv11.app");
        String initial = Files.readString(app);
        assertFalse(hosted(source, temporary.newFolder().toPath()).contains("HostedPushColumns.Table T$"));
        for (String implementation : List.of("spp.lib.LongColumnStore", "com.servpp.generator.openapi.OtherRowStore")) {
            Files.writeString(app, initial + ROWS.replace("spp.lib.LongColumnStore", implementation));
            String unit = hosted(source, temporary.newFolder().toPath());
            assertTrue(unit.contains("HostedPushColumns.table(\"Position\", \"" + implementation + ";columns=balance;capacity=65536\")"));
            assertTrue(unit.contains("char column$"));
        }
    }

    @Test public void rowBindingsKeepFieldsAndCapacityLocalToEachType() throws Exception {
        Path source = tuned(false);
        Path app = source.resolve("opexv11.app");
        String items = ROWS.replace("Position", "QueueItem").replace("balance", "qty,claim").replace("65536", "65537");
        Files.writeString(app, Files.readString(app) + ROWS + items);
        String unit = hosted(source, temporary.newFolder().toPath());
        assertTrue(unit.contains("char column$ = (char) T$.allocate(this)"));
        assertTrue(unit.contains("int column$ = (int) T$.allocate(this)"));
        for (String field : List.of("balance", "qty", "claim"))
            assertTrue(unit.contains("T$.column(\"" + field + "\")"));
    }

    @Test public void invalidRowBindingsAndRemovedKeysAreRejected() throws Exception {
        Path source = tuned(false);
        Path app = source.resolve("opexv11.app");
        String initial = Files.readString(app);
        String[][] invalid = {
                {ROWS + ROWS, "Duplicate row binding"},
                {ROWS.replace("65536", "0"), "capacity must be a positive int"},
                {ROWS.replace(" capacity: \"65536\";", ""), "requires the parameters columns and capacity"},
                {ROWS.replace("columns: \"balance\"; ", ""), "requires the parameters columns and capacity"},
                {ROWS.replace("balance", "balance,balance"), "distinct"},
                {ROWS.replace("balance", "account"), "scalar 64-bit quantum field"},
                {ROWS.replace("balance", "missing"), "scalar 64-bit quantum field"},
                {ROWS.replace("Position", "Missing"), "unknown participant"},
                {ROWS.replace("columns:", "unknownParam:"), "unknown parameter unknownParam"},
                {ROWS.replace("spp.lib.LongColumnStore", "Bad()"), "qualified implementation"},
                {"hosted.rows.layout = object;", "has been removed"},
                {ROWS + "hosted.rows.columns = Position.balance;", "has been removed"},
                {"hosted.rows.capacity = Position : 50;", "has been removed"}
        };
        for (String[] example : invalid) {
            Files.writeString(app, initial + example[0]);
            var failure = assertThrows(Exception.class, () -> hosted(source, temporary.newFolder().toPath()));
            var messages = new StringBuilder();
            for (Throwable error = failure; error != null; error = error.getCause()) messages.append(error).append('\n');
            assertTrue(example[0] + "\n" + messages, messages.toString().contains(example[1]));
        }
    }

    @Test public void acceptNumberComesFromTheItemOrderKeyAndNoLaneKeysExist() throws Exception {
        Path source = tuned(true);
        String unit = hosted(source, temporary.newFolder().toPath());
        assertTrue(unit, unit.contains("public String laneAcceptNumber() { return \"request.acceptNo\"; }"));
        assertFalse(unit.contains("laneAcceptTime"));
        assertFalse(unit.contains("laneRecord"));
        Path app = source.resolve("opexv11.app");
        Files.writeString(app, Files.readString(app) + "\nhosted.lanes.record = x;\n");
        var failure = assertThrows(Exception.class, () -> hosted(source, temporary.newFolder().toPath()));
        assertTrue(failure.toString(), failure.toString().contains("hosted.lanes.record"));
    }
}
