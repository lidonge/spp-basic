package com.servpp.generator.deploy;

import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class GeneratedApplicationDeploymentMergeTest {
    @org.junit.Rule public final org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

    @Test public void colocatedDomainsMergeDistinctRoutesAndDeduplicateSharedTargets() {
        var target = new Properties();
        target.setProperty("domainRoutes", "customer");
        target.setProperty("domainRoute.customer.endpoint", "http://customer:8087");
        var source = new Properties();
        source.setProperty("domainRoutes", "product,customer");
        source.setProperty("domainRoute.customer.endpoint", "http://customer:8087");
        source.setProperty("domainRoute.product.endpoint", "http://product:8088");
        DeploymentCompiler.merge(target, source);
        assertEquals("customer,product", target.getProperty("domainRoutes"));
        assertEquals("http://customer:8087", target.getProperty("domainRoute.customer.endpoint"));
        assertEquals("http://product:8088", target.getProperty("domainRoute.product.endpoint"));
    }
    @Test public void sameTargetWithDifferentEndpointsStillRejectsDeployment() {
        var target = new Properties(); target.setProperty("domainRoute.customer.endpoint", "http://first:8087");
        var source = new Properties(); source.setProperty("domainRoute.customer.endpoint", "http://second:8087");
        var failure = assertThrows(IllegalStateException.class, () -> DeploymentCompiler.merge(target, source));
        assertEquals("APP_SHARED_RESOURCE_CONFIGURATION_CONFLICT: domainRoute.customer.endpoint", failure.getMessage());
    }

    @Test public void routesAndRpcTokensRequireAnExtensionDuringCompilation() throws Exception {
        var root = temp.getRoot().toPath();
        var domain = java.nio.file.Files.createDirectories(root.resolve("domains/orders"));
        java.nio.file.Files.writeString(root.resolve("applications.properties"),
                "application.count=1\napplication.0.domains=orders\napplication.0.name=shop\n");
        for (String key : java.util.List.of("domainRoutes", "config.domainRpcToken")) {
            var physical = key + "=declared\n";
            java.nio.file.Files.writeString(root.resolve("physical.properties"), physical);
            java.nio.file.Files.writeString(domain.resolve("physical.properties"), physical);
            for (String implicitDomain : new String[]{"orders", null}) {
                var failure = assertThrows(IllegalStateException.class, () -> DeploymentCompiler.resolve(root, implicitDomain, false));
                assertTrue(failure.getMessage().contains("orders requires Enterprise"));
                var resolved = DeploymentCompiler.resolve(root, implicitDomain, true).getFirst();
                assertEquals("declared", resolved.physical().getProperty(key));
            }
        }
    }
}
