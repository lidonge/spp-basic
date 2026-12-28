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
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * {@code hosted.entry.cells} is an APP key (it was the JVM property spp.hostedPush.entryCells). Since SPI 2 it selects
 * nothing for quantum fields (PUSH_APP_KEY_NO_EFFECT); its name checks stay.
 */
public class EntryCellsKeyTest {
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
        String text = Files.readString(app).replace("decimal (18,10) as long;\n", "decimal (18,10) as long;\n" + LONGS);
        Files.writeString(app, text + "\nhosted.atomic.typedTransfers = true;\n" + extraApp);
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

    /** The default is empty; since SPI 2 a set key leaves the unit byte-identical and warns PUSH_APP_KEY_NO_EFFECT. */
    @Test public void theKeyIsReadButOnlyWarns() throws Exception {
        String plain = generate("");
        assertFalse(noEffect().toString(), noEffect().stream().anyMatch(w -> w.contains("key=hosted.entry.cells")));
        assertEquals(plain, generate("hosted.entry.cells = MarketAccount.cash, Position.balance;\n"));
        assertEquals(noEffect().toString(), 1, noEffect().stream().filter(w -> w.contains(" key=hosted.entry.cells: ")).count());
    }

    @Test public void malformedNamesAndUnknownEntryKeysAreRejected() throws Exception {
        var bad = assertThrows(Exception.class, () -> generate("hosted.entry.cells = MarketAccount;\n"));
        assertTrue(chain(bad), chain(bad).contains("hosted.entry.cells"));
        var unknown = assertThrows(Exception.class, () -> generate("hosted.entry.bogus = true;\n"));
        assertTrue(chain(unknown), chain(unknown).contains("hosted.entry.bogus"));
    }
}
