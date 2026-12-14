package com.servpp.lang.models.app;

import org.junit.Test;

import static org.junit.Assert.*;

public class TableStorageTest {
    @Test public void acceptsWhitelistedNamesAndRendersOneAlterTable() {
        assertEquals("alter table T set (fillfactor=70, autovacuum_vacuum_scale_factor=0, autovacuum_enabled=true)",
                TableStorage.alterTableSql("T", "fillfactor=70,autovacuum_vacuum_scale_factor=0,autovacuum_enabled=true"));
        assertNull(TableStorage.alterTableSql("T", ""));
    }

    @Test public void rejectsUnknownNamesBadValuesRangesAndDuplicates() {
        assertEquals("unknown", TableStorage.check("toast_tuple_target", "100"));
        assertEquals("range", TableStorage.check("fillfactor", "5"));
        assertEquals("range", TableStorage.check("fillfactor", "101"));
        assertEquals("value", TableStorage.check("fillfactor", "7.5"));
        assertEquals("value", TableStorage.check("autovacuum_enabled", "1"));
        assertEquals("value", TableStorage.check("fillfactor", "1; drop table x"));
        assertNull(TableStorage.check("autovacuum_vacuum_scale_factor", "0.05"));
        assertThrows(IllegalArgumentException.class, () -> TableStorage.parse("fillfactor=70,fillfactor=80"));
        assertThrows(IllegalArgumentException.class, () -> TableStorage.parse("fillfactor"));
        assertTrue(TableStorage.message("nope", "1", "unknown").contains("fillfactor"));
    }
}
