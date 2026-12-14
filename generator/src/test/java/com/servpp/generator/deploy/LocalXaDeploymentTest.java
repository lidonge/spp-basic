package com.servpp.generator.deploy;

import java.util.Map;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class LocalXaDeploymentTest {
    private static Properties records(String database) {
        var domain = new Properties();
        domain.setProperty("deployment.environment", "develop");
        domain.setProperty("deployment.transactionMode", "XA");
        domain.setProperty("backends", "db");
        domain.setProperty("backend.db.adapter", "localJdbc");
        domain.setProperty("backend.db.bindings", "xa:records");
        domain.setProperty("backend.db.config.datasourceUrl", "jdbc:h2:mem:" + database);
        return domain;
    }

    @Test public void localXaRequiresOneOrdinarySourceAndCannotJoinASeataBranch() {
        var app = new Properties();
        app.setProperty("environment", "develop");
        app.setProperty("transactionMode", "XA");
        app.setProperty("transactionResource", "records");
        var second = records("shared");
        var domains = Map.of("first", records("shared"), "second", second);
        DeploymentContracts.validate(app, "", domains);
        second.setProperty("backend.db.config.datasourceUrl", "jdbc:h2:mem:other");
        var split = assertThrows(IllegalStateException.class, () -> DeploymentContracts.validate(app, "", domains));
        assertTrue(split.getMessage().contains("SPP_XA_MULTI_DATASOURCE"));
        second.setProperty("backend.db.adapter", "seata");
        second.setProperty("backend.db.config.datasourceProxyMode", "XA");
        second.setProperty("backend.db.config.transactionServiceGroup", "group");
        var mixed = assertThrows(IllegalStateException.class, () -> DeploymentContracts.validate(app, "", domains));
        assertTrue(mixed.getMessage().contains("SPP_XA_MULTI_DATASOURCE"));
    }
}
