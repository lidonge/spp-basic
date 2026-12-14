package com.servpp.generator.deploy;

import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import com.servpp.service.runtime.PhyValue;
import java.util.Properties;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class PhysicalValueTest {
    @org.junit.Rule public final org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

    @Test public void emittedStringEscapesControlCharactersAndEmptyPlaceholderDefault() throws Exception {
        String key = "spp.test.missing." + java.util.UUID.randomUUID();
        String value = "row\r\n\t${" + key + "}data";
        var root = temp.getRoot().toPath();
        var source = root.resolve("Text.java");
        java.nio.file.Files.writeString(source, "public class Text { public static String value() { return "
                + JavaConstant.emit(value) + "; }}");
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, source.toString()));
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            assertEquals("row\r\n\tdata", loader.loadClass("Text").getMethod("value").invoke(null));
        }
    }

    @Test public void compilerPreservesPlaceholdersAndEmitsIndividualLookups() {
        String key = "test.phy-value";
        String previous = System.getProperty(key);
        try {
            System.setProperty(key, "build-host");
            var properties = new Properties();
            properties.setProperty("config.sample", "prefix-${test.phy-value:a:b}");
            var catalog = PhysicalRuntimeCatalog.fromProperties(properties);
            assertEquals("prefix-${test.phy-value:a:b}", catalog.configuration().get("sample"));
            var code = JavaConstant.emit(catalog);
            assertFalse(code.contains("build-host"));
            assertTrue(code, code.contains("PhyValue.prop(\"test.phy-value\", \"a:b\")"));
            assertEquals("build-host", PhyValue.prop(key, "default"));
            assertEquals("prefix-build-host/a:b", PhysicalRuntimeCatalog.resolveConfigValue(
                    catalog.configuration().get("sample") + "/${spp.missing.test:a:b}"));
            assertEquals("prefix-${test.phy-value:a:b}", catalog.configuration().get("sample"));
            assertEquals(System.getenv("PATH"), PhyValue.prop("path", "default"));
        } finally {
            if (previous == null) System.clearProperty(key); else System.setProperty(key, previous);
        }
    }

    @Test
    public void generatedDeploymentResolvesConfigPlaceholders() throws Exception {
        String previousEndpoint = System.getProperty("spp.test.customer.endpoint");
        String previousJdbcUrl = System.getProperty("spp.test.local.jdbc.url");
        try {
            System.setProperty("spp.test.customer.endpoint", "https://customer.override.test/query");
            System.setProperty("spp.test.local.jdbc.url", "jdbc:h2:mem:spp-placeholder-local");
            PhysicalRuntimeCatalog input = PhysicalRuntimeCatalog.fromProperties(new ByteArrayInputStream(
                    ("backends=localJdbc\n"
                            + "backend.localJdbc.bindings=\n"
                            + "backend.localJdbc.config.datasourceUrl=${spp.test.local.jdbc.url}\n"
                            + "backend.localJdbc.config.driverClassName=${spp.test.missing.driver:org.h2.Driver}\n"
                            + "remoteServices=queryCustomer\n"
                            + "remote.queryCustomer.adapter=httpJson\n"
                            + "remote.queryCustomer.config.endpoint=${spp.test.customer.endpoint}\n"
                            + "remote.queryCustomer.config.timeoutMillis=${spp.test.missing.timeout:2500}\n"
                            + "repositories=objectStore\n"
                            + "repository.objectStore.adapter=jdbcObjectRepository\n"
                            + "repository.objectStore.config.datasourceUrl=${spp.test.object.url:jdbc:h2:mem:spp-object}\n"
                            + "quantumStores=globalQuantum\n"
                            + "quantumStore.globalQuantum.attributes=CreditAccount.availableCredit\n"
                            + "quantumStore.globalQuantum.adapter=jdbcQuantum\n"
                            + "quantumStore.globalQuantum.config.datasourceUrl=${spp.test.quantum.url:jdbc:h2:mem:spp-quantum}\n")
                            .getBytes(StandardCharsets.UTF_8)));

            var root = java.nio.file.Files.createTempDirectory("phy-values");
            var source = root.resolve("Values.java");
            String type = PhysicalRuntimeCatalog.class.getName();
            java.nio.file.Files.writeString(source, "public class Values { public static " + type
                    + " read() { return " + JavaConstant.emit(input) + "; } }");
            assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, source.toString()));
            PhysicalRuntimeCatalog catalog;
            try (var loader = new java.net.URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
                catalog = (PhysicalRuntimeCatalog) loader.loadClass("Values").getMethod("read").invoke(null);
            }
            assertEquals("jdbc:h2:mem:spp-placeholder-local",
                    catalog.backends().get(0).configuration().get("datasourceUrl"));
            assertEquals("org.h2.Driver",
                    catalog.backends().get(0).configuration().get("driverClassName"));
            assertEquals("https://customer.override.test/query",
                    catalog.remoteAdapters().get(0).configuration().get("endpoint"));
            assertEquals("2500", catalog.remoteAdapters().get(0).configuration().get("timeoutMillis"));
            assertEquals("jdbc:h2:mem:spp-object",
                    catalog.repositoryAdapters().get(0).configuration().get("datasourceUrl"));
            assertEquals("jdbc:h2:mem:spp-quantum",
                    catalog.quantumStores().get(0).configuration().get("datasourceUrl"));
        } finally {
            restoreSystemProperty("spp.test.customer.endpoint", previousEndpoint);
            restoreSystemProperty("spp.test.local.jdbc.url", previousJdbcUrl);
        }
    }


    private static void restoreSystemProperty(String key, String previous) {
        if (previous == null) System.clearProperty(key); else System.setProperty(key, previous);
    }
}
