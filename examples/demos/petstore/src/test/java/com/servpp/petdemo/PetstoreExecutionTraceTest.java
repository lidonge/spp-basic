package com.servpp.petdemo;

import com.servpp.service.trace.ExecutionTrace;
import com.servpp.service.trace.SppTrace;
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

    private static PetstoreTestSupport openShop() {
        return new PetstoreTestSupport("jdbc:h2:mem:petstore-trace-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

    private static SppTrace.Step step(SppTrace trace, String type, String service) {
        return trace.steps().stream().filter(step -> step.type().equals(type) && step.service().equals(service))
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + type + " for " + service + "\n" + trace.format()));
    }
}
