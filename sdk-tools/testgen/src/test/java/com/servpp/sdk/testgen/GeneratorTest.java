package com.servpp.sdk.testgen;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Generation and mutant enumeration over the petstore demo model (no build, no test run). */
public class GeneratorTest {
    private static final Path PETSTORE = Path.of("../../examples/demos/petstore/src/main/spp");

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
}
