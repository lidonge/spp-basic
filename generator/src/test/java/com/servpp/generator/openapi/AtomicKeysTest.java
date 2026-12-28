package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;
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
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The atomic keys: both off is the default output; each is a documented APP key with its precondition checked. */
public class AtomicKeysTest {
    private static final String LONGS = "decimal MarketAccount.cash, QueueItem.budget, QueueItem.left, QueueItem.gain, QueueItem.release, QueueItem.qty, QueueItem.claim, QueueItem.improvement, OrderRequest.quantity, OrderRequest.budget, Position.balance, Market.quantityTick, Market.minOrder, Market.maxOrder, Fill.quantity, Fill.buyerFee, Fill.sellerFee, Remainder.quantity as long(19,10);\n";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    /** The domain of the last unit generated. */
    private SppDomain domain;

    private String generate(String extraApp) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String filename : List.of("opexv11.spp", "opexv11.app", "opexv11.phy"))
            try (var input = getClass().getResourceAsStream("/opex-trading-v011/" + filename)) {
                Files.copy(input, source.resolve(filename));
            }
        Path app = source.resolve("opexv11.app");
        Files.writeString(app, Files.readString(app).replace("decimal (18,10) as long;\n", "decimal (18,10) as long;\n" + LONGS) + "\n" + extraApp);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("opexv11")));
        domain = inspected.get();
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "OrderBook");
        return HostedPushJava.generate(inspected.get(), "OrderBook", group).java();
    }

    private static String chain(Throwable failure) {
        var text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) text.append(t).append('\n');
        return text.toString();
    }

    /** The PUSH_APP_KEY_NO_EFFECT warnings of the last domain, as the generator reports them (OptionalEnhancements). */
    private List<String> noEffect() {
        return new OptionalEnhancements().warnings(domain).stream().filter(w -> w.startsWith("PUSH_APP_KEY_NO_EFFECT")).toList();
    }

    /**
     * Off is the default output. Since SPI 2 the keys select nothing for quantum fields: a set key
     * leaves the unit byte-identical and warns PUSH_APP_KEY_NO_EFFECT, one warning per set key.
     */
    @Test public void offIsTheDefaultAndASetKeyOnlyWarns() throws Exception {
        String plain = generate("");
        assertEquals(List.of(), noEffect());
        assertEquals(plain, generate("hosted.atomic.typedTransfers = false;\nhosted.atomic.coalesceCredits = false;\n"));
        assertEquals(List.of(), noEffect());
        assertEquals(plain, generate("hosted.atomic.typedTransfers = true;\n"));
        assertEquals(noEffect().toString(), 1, noEffect().size());
        assertTrue(noEffect().get(0), noEffect().get(0).startsWith("PUSH_APP_KEY_NO_EFFECT: domain=opexv11 key=hosted.atomic.typedTransfers = true: "));
        assertEquals(plain, generate("hosted.atomic.typedTransfers = true;\nhosted.atomic.coalesceCredits = true;\n"));
        assertEquals(noEffect().toString(), 2, noEffect().size());
        assertTrue(noEffect().get(1), noEffect().get(1).contains(" key=hosted.atomic.coalesceCredits = true: "));
    }

    @Test public void coalescingNeedsTypedTransfersAndUnknownAtomicKeysAreRejected() throws Exception {
        var coalesce = assertThrows(Exception.class, () -> generate("hosted.atomic.coalesceCredits = true;\n"));
        assertTrue(chain(coalesce), chain(coalesce).contains("hosted.atomic.coalesceCredits = true needs hosted.atomic.typedTransfers = true"));
        var unknown = assertThrows(Exception.class, () -> generate("hosted.atomic.bogus = true;\n"));
        assertTrue(chain(unknown), chain(unknown).contains("hosted.atomic.bogus"));
    }
}
