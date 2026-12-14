package com.servpp.petdemo;

import com.servpp.petdemo.generated.PetstoreApplication;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class PetstoreDataSourcesTest {
    @Test public void generatedDataSourcesOpenTheConfiguredDatabaseWithoutInjection() throws Exception {
        String property = "spp.petstore.datasource-url";
        String url = "jdbc:h2:mem:production_" + UUID.randomUUID();
        String previous = System.setProperty(property, url);
        try {
            var sources = new PetstoreApplication.DataSources();
            try (var writer = sources.shopDatabase.getConnection(); var statement = writer.createStatement()) {
                statement.execute("create table startup_probe (id integer primary key)");
                assertEquals(1, statement.executeUpdate("insert into startup_probe values (42)"));
                try (var reader = sources.shopDatabase.getConnection(); var read = reader.createStatement();
                     var row = read.executeQuery("select id from startup_probe")) {
                    assertTrue(row.next());
                    assertEquals(42, row.getInt(1));
                }
            }
        } finally {
            if (previous == null) System.clearProperty(property); else System.setProperty(property, previous);
        }
    }
}
