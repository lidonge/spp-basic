package com.servpp.petdemo;

import com.servpp.service.trace.ExecutionTrace;
import com.servpp.service.trace.SppTrace;
import com.servpp.service.trace.TraceDiff;
import com.servpp.petdemo.generated.petshop.model.ReceiveShopStockRequest;
import com.servpp.service.test.SppTestFailure;
import com.servpp.service.test.SppTestRun;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PetstoreExecutionTraceTest {
    @Test void tracesActualCrossDomainQueriesAndStockTransfer() {
        try (var shop = openShop()) {
            var session = shop.openStore("TRACE", false);
            int before = shop.inventory(session).path("available").asInt();
            SppTrace trace;
            try (var capture = ExecutionTrace.capture()) {
                shop.receive("CAT-001", 2);
                trace = capture.trace();
                assertEquals(trace.id(), ExecutionTrace.id());
            }
            assertNull(ExecutionTrace.id());
            assertEquals(before + 2, shop.inventory(session).path("available").asInt());

            assertEquals("petshop.receiveShopStock", trace.steps().getFirst().service());
            var requirement = step(trace, "require", "petshop.checkStockReceiptQuantity");
            assertEquals("petshop/catalogue/petshop-scene-receiveShopStock.spp:4", requirement.location());
            assertTrue(requirement.facts().path("passed").asBoolean());
            assertTrue(trace.steps().stream().anyMatch(step -> step.type().equals("check")
                    && step.facts().path("passed").asBoolean()));

            var read = step(trace, "query", "petshop.findGoods");
            assertEquals("CAT-001", read.facts().path("keys").path(0).asText());
            assertEquals(1, read.facts().path("rows").asInt());
            var transfer = step(trace, "transfer", "inventory.receiveInventory");
            assertEquals("inventory/inventory.spp:220", transfer.location());
            assertTrue(transfer.facts().path("from").asText().contains("balance"));
            assertTrue(transfer.facts().path("to").asText().contains("available"));
            assertEquals(2, transfer.facts().path("amount").asInt());
            assertEquals(10, transfer.facts().path("toBefore").asInt());
            assertEquals(12, transfer.facts().path("toAfter").asInt());
            assertEquals(2, transfer.facts().path("fromBefore").asInt() - transfer.facts().path("fromAfter").asInt());

            var exited = step(trace, "exit", "inventory.receiveInventory");
            assertEquals(12, exited.facts().path("stockLine").path("available").asInt());
        }
    }

    @Test void recordsRejectedRequireAndSkipsTransfer() {
        try (var shop = openShop(); var capture = ExecutionTrace.capture()) {
            var rejection = assertThrows(IllegalStateException.class, () -> shop.receive("CAT-001", 0));
            assertEquals("INVALID_QUANTITY", rejection.getMessage());
            var trace = capture.trace();
            var requirement = step(trace, "require", "petshop.checkStockReceiptQuantity");
            assertFalse(requirement.facts().path("passed").asBoolean());
            assertEquals("require(stockReceiptAgreement.quantity > 0)", requirement.facts().path("expression").asText());
            assertEquals("INVALID_QUANTITY", step(trace, "outcome", "petshop.receiveShopStock").facts().path("code").asText());
            assertTrue(trace.steps().stream().noneMatch(step -> step.type().equals("transfer")));
        }
    }

    @Test void formatsRejectedAndExceptionalSppStacks() {
        try (var shop = openShop(); var capture = ExecutionTrace.capture()) {
            assertThrows(IllegalStateException.class, () -> shop.receive("CAT-001", 0));
            var failure = capture.failure();
            assertNotNull(failure);
            assertTrue(failure.rejected());
            assertEquals(capture.trace().id(), failure.traceId());
            var stack = failure.format(false);
            assertTrue(stack.contains("at petshop.receiveShopStock  scenario  petshop/catalogue/petshop-scene-receiveShopStock.spp:19"), stack);
            assertTrue(stack.contains("at petshop.checkStockReceiptQuantity  atomic check  petshop/catalogue/petshop-scene-receiveShopStock.spp:4"), stack);
            assertTrue(stack.contains("require(stockReceiptAgreement.quantity > 0)"), stack);
            assertTrue(stack.contains("quantity=0"), stack);
        }

        try (var shop = openShop(); var capture = ExecutionTrace.capture()) {
            var request = (ReceiveShopStockRequest) shop.request("receiveShopStock", Map.of("goods", Map.of("sku", "CAT-001")));
            request.setStockReceiptAgreement(null);
            assertThrows(RuntimeException.class, () -> shop.execute("receiveShopStock", request));
            var failure = capture.failure();
            assertNotNull(failure);
            assertFalse(failure.rejected());
            var stack = failure.format(false);
            assertTrue(stack.contains("petshop/catalogue/petshop-scene-receiveShopStock.spp:4"), stack);
            assertFalse(stack.contains("SimpleCheckStockReceiptQuantity.java"), stack);
            assertTrue(failure.format(true).contains("SimpleCheckStockReceiptQuantity.java"), failure.format(true));
        }
    }

    @Test void nativeRunnerReleasesCompletedRequests(@TempDir Path directory) throws Exception {
        String property = "spp.test.trace.directory";
        String previous = System.getProperty(property);
        System.setProperty(property, directory.toString());
        try (var test = SppTestRun.functional("fixture.spptest", "Repeated requests", "petshop", "petstore", null)) {
            for (int i = 0; i < 12; i++) {
                test.request("receiveShopStock", Map.of("goods", Map.of("sku", "CAT-001"),
                        "stockReceiptAgreement", Map.of("quantity", 0)));
                test.expectRejected("INVALID_QUANTITY");
            }
            var field = SppTestRun.class.getDeclaredField("requestTraces");
            field.setAccessible(true);
            var history = (List<?>) field.get(test);
            assertEquals(0, history.stream().filter(SppTrace.class::isInstance).count());
            test.finish();
            var failure = assertThrows(SppTestFailure.class, test::expectAccepted);
            assertTrue(failure.getMessage().contains("matched the passing trace through request 12"), failure::getMessage);
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    @Test void aFailedNativeAssertionComparesWithTheLastPassingTrace(@TempDir Path directory) {
        String property = "spp.test.trace.directory";
        String previous = System.getProperty(property);
        System.setProperty(property, directory.toString());
        try {
            stockCheckTest(1);
            for (int run = 0; run < 2; run++) {
                var failure = assertThrows(SppTestFailure.class, () -> stockCheckTest(0));
                String report = failure.getMessage();
                assertTrue(report.contains("fixture.spptest:8"), report);
                assertTrue(report.contains("S++ failure: rejected INVALID_QUANTITY"), report);
                assertTrue(report.contains("First divergence at step 1"), report);
                assertTrue(report.contains("stockReceiptAgreement.quantity"), report);
                assertTrue(report.contains("expected: 1") && report.contains("actual:   0"), report);
                assertTrue(report.contains(".spptrace.json"), report);
            }
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    private void stockCheckTest(int quantity) {
        try (var test = SppTestRun.unit("fixture.spptest", "Stock check", "petshop", "petstore",
                "spp.petstore.datasource-url", "checkStockReceiptQuantity")) {
            test.givenParticipant("stockReceiptAgreement", Map.of("quantity", quantity));
            test.at(8).expectAccepted();
            test.finish();
        }
    }

    private static SppTrace catalogue(PetstoreTestSupport shop, Map<String, ?> request) {
        try (var capture = ExecutionTrace.capture()) {
            var result = shop.call("browseShopProducts", request);
            assertTrue(result.toString().contains("CAT-001"), result::toString);
            return capture.trace();
        }
    }

    private static PetstoreTestSupport openShop() {
        return new PetstoreTestSupport("jdbc:h2:mem:petstore-trace-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

    private static SppTrace.Step step(SppTrace trace, String type, String service) {
        return trace.steps().stream().filter(step -> step.type().equals(type) && step.service().equals(service))
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + type + " for " + service + "\n" + trace.format()));
    }
}
