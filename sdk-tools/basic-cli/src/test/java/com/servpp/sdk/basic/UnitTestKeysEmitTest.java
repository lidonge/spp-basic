package com.servpp.sdk.basic;

import com.servpp.lang.models.QuantumServiceAttribute;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppService;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class UnitTestKeysEmitTest {
    @Test public void keysParticipantsDependsOnGraphAndAttributes() {
        for (boolean declared : new boolean[]{false, true}) {
            assertKeyRule(declared, false, false, false);
            assertKeyRule(declared, false, true, true);
            assertKeyRule(declared, true, false, true);
            assertKeyRule(declared, true, true, true);
        }
    }

    @Test public void declarationAloneAllocatesNoKeys() {
        var service = new SppService("transfer");
        service.setDeclaredQuantumService(true);
        assertTrue(SpringTestEmitter.UnitTestKeys.allocate(new SppDomain("shop"), service).isEmpty());
    }

    private static void assertKeyRule(boolean declared, boolean graph, boolean attributes, boolean expected) {
        var service = new SppService("transfer");
        service.setDeclaredQuantumService(declared);
        service.quantumParticipantGraph = graph;
        if (attributes) service.addQuantumServiceAttribute(new QuantumServiceAttribute(0, "transfer", "Buyer.wallet", "wallet"));
        assertEquals("declared=" + declared + ", graph=" + graph + ", attributes=" + attributes,
                expected, SpringTestEmitter.UnitTestKeys.keysParticipants(service));
    }
}
