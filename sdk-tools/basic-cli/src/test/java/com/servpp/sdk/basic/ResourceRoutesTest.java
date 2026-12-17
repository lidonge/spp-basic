package com.servpp.sdk.basic;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ResourceRoutesTest {
    @Test public void inflectsOnlyTheLastWord() {
        assertEquals("billing-terms", ResourceRoutes.collection("BillingTerms"));
        assertEquals("regulatory-limits", ResourceRoutes.collection("RegulatoryLimits"));
        assertEquals("card-statuses", ResourceRoutes.collection("CardStatus"));
        assertEquals("charge-off-losses", ResourceRoutes.collection("ChargeOffLoss"));
        assertEquals("entries", ResourceRoutes.collection("Entry"));
        assertEquals("keys", ResourceRoutes.collection("Key"));
    }
}
