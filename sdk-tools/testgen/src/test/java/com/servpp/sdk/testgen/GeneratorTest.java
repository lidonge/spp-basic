package com.servpp.sdk.testgen;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Generation and mutant enumeration over the petstore demo model (no build, no test run). */
public class GeneratorTest {
    private static final Path PETSTORE = Path.of("../../examples/demos/petstore/src/main/spp");
    private static final Path BANK = Path.of("../../examples/demos/bank-deposit/src/main/spp");

    @Test
    public void generatesBoundaryConservationAndCalculationTests() throws Exception {
        var model = Model.load(PETSTORE, "petshop");
        var generator = new Generator(model).generate();
        var suite = Generator.render("petshop", "petstore", generator.tests, false);
        // checkPaymentEligibility: status == UNPAID, then wallet >= total
        assertTrue(suite.contains("given buyer { wallet = 99.99 }\n    expect rejected INSUFFICIENT_FUNDS;"));
        assertTrue(suite.contains("given shopOrder { status = PAID; total = 100.00 }"));
        // payOrderFunds: buyer.wallet -> merchant.cash : paymentAgreement.paymentAmount
        assertTrue(suite.contains("expect buyer.wallet == -30.00;\n    expect merchant.cash == 30.00;"));
        assertTrue(generator.tests.stream().anyMatch(t -> t.kind.equals("calculation") && !t.probes.isEmpty()));
        assertTrue(generator.skipped.stream().anyMatch(s -> s.service().equals("checkOrderReservation")));
    }

    @Test
    public void usesAppFixtureKeysAndProviderWireNames() throws Exception {
        var model = Model.load(PETSTORE, "petshop");
        var generator = new Generator(model).generate();
        assertEquals(java.util.List.of("buyer.membershipNumber"), model.entities.get("Cart").keys());
        var test = generator.tests.stream().filter(t -> t.service.equals("placeShopOrder") && t.profile == 4)
                .findFirst().orElseThrow();
        var cart = test.rows.stream().filter(row -> row.entity().equals("Cart")).findFirst().orElseThrow();
        assertEquals(ScenarioFixtures.at(test.given, "buyer.membershipNumber"), cart.key());
        assertEquals(cart.key(), ScenarioFixtures.at(cart.fields(), "buyer.membershipNumber"));
        assertEquals(java.util.List.of(), cart.fields().get("lines"));
        assertTrue(java.util.Set.of("addCartItem", "setCartQuantity").contains(test.setup.scenario().name()));
        assertEquals(test.given.get("goods").get("sku"), ScenarioFixtures.at(test.setup.request(), "goods.sku"));
        assertTrue(generator.addFake(test, "inventory.findStockLineCollection")
                || test.fakes.containsKey("inventory.findStockLineCollection"));
        var fake = test.fakes.get("inventory.findStockLineCollection");
        var stock = fake.arguments().getFirst();
        assertEquals("stockLines", stock.param().name());
        assertEquals("StockLine", stock.param().typeName());
        assertEquals(1, stock.param().type().array());
        assertTrue(stock.value() instanceof java.util.List<?> rows && rows.size() == 1);
    }

    @Test
    public void generatesConditionalQuantumProfilesAndCompositeFixtures() throws Exception {
        var model = Model.load(BANK, "bankdeposit");
        var generator = new Generator(model).generate();
        assertEquals(java.util.List.of("customerNumber", "tariff"), model.entities.get("DepositFeeRate").keys());
        assertTrue(generator.tests.stream().anyMatch(t -> t.service.equals("settleCashDeposit")
                && t.kind.equals("conservation") && t.name.contains("branch")));
        assertTrue(generator.tests.stream().anyMatch(t -> t.service.equals("checkCoreDepositReversalEligibility")
                && t.expectations.contains("expect rejected EN111;")));
    }

    @Test
    public void generatesFunctionalTestsPerRejectionCodeAndRecordedParticipantTests() throws Exception {
        var model = Model.load(PETSTORE, "petshop");
        var generator = new Generator(model).generate();
        var suite = Generator.render("petshop", "petstore", generator.tests, false);
        // setCartQuantity: checkCartQuantityAgreementInput runs on request values before any read
        assertTrue(suite.contains("scenario setCartQuantity {\n    request { buyer = { membershipNumber = \"X1\" }; goods = { sku = \"X1\" };"
                + " cartQuantityAgreement = { quantity = -1 } }\n    expect rejected INVALID_QUANTITY;\n    expect journal count 0;"));
        assertTrue(generator.tests.stream().anyMatch(t -> t.kind.equals("functional-recorded") && t.record));
        // checks with loops or participant identity are recorded on profiles, not skipped
        assertTrue(generator.tests.stream().anyMatch(t -> t.kind.equals("recorded-check") && t.service.equals("checkCart")));
        // a participant holding a collection gets one element in profile C
        assertTrue(generator.tests.stream().anyMatch(t -> t.service.equals("removeCartProduct") && t.name.contains("profile C")
                && t.given.get("cart").get("lines") instanceof java.util.List<?> lines && lines.size() == 1));
        assertTrue(model.rejectionCodes().contains("INVALID_QUANTITY"));
    }

    @Test
    public void mutantsApplyAtExactSourcePositions() throws Exception {
        var model = Model.load(PETSTORE, "petshop");
        var mutants = new Mutants(model).enumerate().mutants;
        assertTrue(mutants.size() > 100);
        for (String operator : new String[] {"ROR", "RCR", "RQD", "QTD", "QTA", "CRP"})
            assertTrue(operator, mutants.stream().anyMatch(m -> m.operator().equals(operator)));
        for (var mutant : mutants) {
            String text = Files.readString(mutant.file());
            String mutated = mutant.apply(text);
            assertEquals(text.length() - mutant.original().length() + mutant.replacement().length(), mutated.length());
        }
    }

    @Test
    public void aScenarioLoopEndsTheUnconditionalPrefix() throws Exception {
        // The loop body runs zero or more times, so none of its calls is an unconditional step.
        var model = Model.load(Path.of("../basic-cli/src/test/resources/scenario-loop"), "shelves");
        assertEquals(java.util.List.of(), model.scenarios.get("review").steps());
        assertEquals(java.util.List.of("pickFirst", "noteEnd"), model.scenarios.get("applyThree").steps());
    }
}
