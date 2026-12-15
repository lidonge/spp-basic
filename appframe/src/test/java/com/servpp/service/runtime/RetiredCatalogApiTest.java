package com.servpp.service.runtime;

import java.io.ByteArrayInputStream;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

/** The legacy source signatures must never re-enable metadata-driven startup. */
@SuppressWarnings("removal")
public class RetiredCatalogApiTest {
    @Test public void streamIsRejectedBeforeReading() {
        var source = new org.h2.jdbcx.JdbcDataSource();
        source.setURL("jdbc:h2:mem:catalog");
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(
                source, new com.fasterxml.jackson.databind.ObjectMapper(), ignored -> null);
        var input = new ByteArrayInputStream(new byte[]{42});
        assertThrows(UnsupportedOperationException.class, () -> runtime.loadPhysicalRuntimeCatalog(input));
        assertEquals(1, input.available());
    }

    @Test public void runtimeMergeNeverMutatesTheTarget() {
        var target = new Properties();
        var source = new Properties();
        source.setProperty("backends", "localJdbc");
        assertThrows(UnsupportedOperationException.class, () -> GeneratedApplicationDeployment.merge(target, source));
        assertTrue(target.isEmpty());
    }
}
