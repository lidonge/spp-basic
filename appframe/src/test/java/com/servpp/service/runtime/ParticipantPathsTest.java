package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.servpp.service.transaction.BusinessTransactionRejection;
import org.junit.Test;

/** A single-valued participant in the middle of a path that is not set rejects PARTICIPANT_MISSING. */
public class ParticipantPathsTest {
    @Test public void aPresentParticipantIsReturnedAsItIs() {
        Object value = new Object();
        assertSame(value, ParticipantPaths.required(value));
    }

    @Test public void aMissingParticipantRejectsWithTheStableCode() {
        try {
            ParticipantPaths.required(null);
            fail("a null participant in the middle of a path must reject");
        } catch (BusinessTransactionRejection rejected) {
            assertTrue(rejected instanceof ParticipantRejection);
            assertEquals("PARTICIPANT_MISSING", rejected.getMessage());
            assertEquals("PARTICIPANT_MISSING", ((ParticipantRejection) rejected).code());
            assertEquals("PARTICIPANT_MISSING", ((ParticipantRejection) rejected).getFailureCode());
        }
    }
}
