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
