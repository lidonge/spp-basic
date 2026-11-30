package com.servpp.service.transaction.dtm;

import static org.junit.Assert.*;

import org.junit.Test;

public class DtmBranchStoreTest {
    private void barrier(DtmBranchStore store) {
        assertNull(store.begin("g1", "0", "action", DtmBranchStore.STARTED));
        assertEquals(DtmBranchStore.STARTED, store.begin("g1", "0", "action", DtmBranchStore.STARTED));
        store.set("g1", "0", "action", DtmBranchStore.DONE);
        assertEquals(DtmBranchStore.DONE, store.state("g1", "0", "action").orElseThrow());
        assertEquals(DtmBranchStore.DONE, store.begin("g1", "0", "action", DtmBranchStore.STARTED));
        assertTrue(store.state("g1", "0", "compensate").isEmpty());
        store.putEvidence("g1", "0", "{\"quantum\":\"payload\"}");
        assertEquals("{\"quantum\":\"payload\"}", store.evidence("g1", "0").orElseThrow());
        assertTrue(store.any("g1", DtmBranchStore.DONE));
        assertFalse(store.any("g2", DtmBranchStore.DONE));
        // an empty rollback row suspends a late action
        assertNull(store.begin("g1", "1", "action", DtmBranchStore.EMPTY_ROLLBACK));
        assertEquals(DtmBranchStore.EMPTY_ROLLBACK, store.begin("g1", "1", "action", DtmBranchStore.STARTED));
    }

    @Test public void inMemoryBarrier() { barrier(new InMemoryDtmBranchStore()); }

    @Test public void jdbcBarrierSurvivesANewStoreInstance() {
        String url = "jdbc:h2:mem:dtmstore" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        var first = new JdbcDtmBranchStore(url, "", "", "spp_dtm_branch", "CLOB");
        barrier(first);
        var restarted = new JdbcDtmBranchStore(url, "", "", "spp_dtm_branch", "CLOB");
        assertEquals(DtmBranchStore.DONE, restarted.state("g1", "0", "action").orElseThrow());
        assertEquals("{\"quantum\":\"payload\"}", restarted.evidence("g1", "0").orElseThrow());
    }
}
