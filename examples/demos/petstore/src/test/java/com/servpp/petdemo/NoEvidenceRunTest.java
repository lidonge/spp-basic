package com.servpp.petdemo;

import static org.junit.jupiter.api.Assertions.*;

import com.servpp.service.test.SppTestFailure;
import com.servpp.service.test.SppTestRun;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.TransactionContext;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A quantum access adapter that settles outside the local journal (a quantum service, TCC) exposes no test evidence:
 * the runner still runs requests and reply/entity expectations, skips conservation with a notice, and fails only the
 * expectations that need the evidence.
 */
@org.junit.jupiter.api.parallel.Isolated
class NoEvidenceRunTest {
    private static final class OutsideAdapter implements QuantumAccessAdapter {
        @Override public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }
    }

    @Test void withoutEvidenceOnlyTransferAndJournalCountFail(@TempDir Path traces) throws Exception {
        String previous = System.getProperty("spp.test.trace.directory");
        System.setProperty("spp.test.trace.directory", traces.toString());
        var captured = new ByteArrayOutputStream();
        var out = System.out;
        System.setOut(new PrintStream(captured, true, "UTF-8"));
        try (var t = SppTestRun.functional("src/test/spp/product-reply.spptest", "no evidence", "product", "petstore", null)) {
            var field = SppTestRun.class.getDeclaredField("app");
            field.setAccessible(true);
            var app = (com.servpp.service.test.SppTestApp) field.get(t);
            app.runtime.getPhysicalRuntime().setQuantumAccessAdapter(new OutsideAdapter());

            t.scenario("reviseProduct");
            t.given("Product", "FOOD-001", SppTestRun.obj("name", "Cat food", "category", "Food", "cost", new BigDecimal("20.00")));
            t.request("reviseProduct", SppTestRun.obj("product", SppTestRun.obj("productCode", "FOOD-001"),
                    "productRevisionAgreement", SppTestRun.obj("name", "Cat food", "category", "Food",
                            "description", "Everyday cat food", "cost", new BigDecimal("29.90"))));
            t.expectAccepted();
            t.expectValue("reply", null, "text", "==", "Updated Cat food. Price: USD 29.90.");
            t.expectValue("Product", "FOOD-001", "name", "==", "Cat food");

            var transfer = assertThrows(SppTestFailure.class,
                    () -> t.expectTransfer("Product", "FOOD-001", "cost", "Product", "FOOD-001", "cost", new BigDecimal("1")));
            assertTrue(String.valueOf(transfer.getMessage()).contains("expect transfer Product FOOD-001.cost -> Product FOOD-001.cost : 1")
                    && transfer.toString().contains("QUANTUM_TEST_EVIDENCE_UNAVAILABLE"), transfer.toString());
            var count = assertThrows(SppTestFailure.class, () -> t.expectJournalCount(0));
            assertTrue(count.toString().contains("QUANTUM_TEST_EVIDENCE_UNAVAILABLE"), count.toString());
            t.finish();
        } finally {
            System.setOut(out);
            if (previous == null) System.clearProperty("spp.test.trace.directory");
            else System.setProperty("spp.test.trace.directory", previous);
        }
        String text = captured.toString("UTF-8");
        int first = text.indexOf("运行器未检查守恒");
        assertTrue(first >= 0, text);
        assertEquals(first, text.lastIndexOf("运行器未检查守恒"), "the notice is printed once");
        try (var saved = Files.list(traces.resolve("expected"))) {
            assertEquals(1, saved.count(), "a passing test saves its trace baseline");
        }
    }
}
