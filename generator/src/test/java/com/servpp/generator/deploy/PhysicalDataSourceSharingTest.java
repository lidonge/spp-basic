package com.servpp.generator.deploy;

import com.servpp.lang.emit.native_.AppWiringEmit.JdbcSources;
import com.servpp.service.jdbc.JdbcTransactionScope;
import java.util.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

public class PhysicalDataSourceSharingTest {
    @Test public void explicitlySharedJdbcBackendUsesOneEnlistedConnection() throws Exception {
        var sources = new JdbcSources();
        var config = Map.of("driverClassName", "org.h2.Driver", "datasourceUrl", "jdbc:h2:mem:physical_" + UUID.randomUUID(),
                "username", "sa", "password", "");
        String records = sources.add("records", config, true);
        String journal = sources.add("journal", config, true);
        assertEquals(records, journal);
        assertEquals(records, sources.add("other", config, true));
        var different = new HashMap<>(config);
        different.put("password", "different");
        assertNotEquals(records, sources.add("records", different, true));
        assertNotEquals(sources.add("records", config, false), sources.add("journal", config, false));
        var database = new JdbcDataSource();
        database.setURL(config.get("datasourceUrl"));
        var fields = Map.of(records, database);
        JdbcTransactionScope.execute(fields.get(records), connection -> {
            assertSame(connection, JdbcTransactionScope.currentConnection(fields.get(journal)).orElseThrow());
            return null;
        });
    }
}
