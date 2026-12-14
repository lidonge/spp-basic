package com.servpp.generator.deploy;

import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

/** A-433. Check the binding before a generated LocalTx body can be installed. */
public class LocalTxBodyBackendCheckTest {
    private String members(String text, boolean hasExtension, com.servpp.lang.models.SppService... services) throws Exception {
        var properties = new Properties();
        properties.load(new java.io.StringReader(text));
        var domain = new com.servpp.lang.emit.native_.AppWiringEmit.DomainServices(null, java.util.List.of(services));
        return new LocalWiringCompiler(properties, new Properties(), new Properties(), false, hasExtension)
                .members(new com.servpp.lang.emit.native_.AppWiringEmit.JdbcSources(), java.util.List.of(domain), "example");
    }

    private void compile(String text) throws Exception {
        var properties = new Properties();
        properties.load(new java.io.StringReader(text));
        LocalWiringCompiler.checkLocal(PhysicalRuntimeCatalog.fromProperties(properties), "saveCurrentOrder", "at", "currentOrder");
    }

    @Test public void rejectsExternalAdapter() {
        var error = assertThrows(IllegalStateException.class, () ->
                compile("backends=externalTx\nbackend.externalTx.bindings=at:currentOrder\n"));
        assertTrue(error.getMessage(), error.getMessage().contains("physical backend externalTx adapter externalTx; only the localJdbc"));
    }

    @Test public void rejectsUnresolvedTarget() {
        var error = assertThrows(IllegalStateException.class, () ->
                compile("backends=localJdbc\nbackend.localJdbc.bindings=at:other\n"));
        assertTrue(error.getMessage(), error.getMessage().contains("not resolved for at currentOrder"));
    }

    @Test public void localJdbcBinding() throws Exception {
        compile("backends=localJdbc\nbackend.localJdbc.bindings=at:currentOrder\n");
    }

    @Test public void localWithoutBackends() throws Exception { compile(""); }

    @Test public void emitsTheSameBackendCapabilitiesItChecks() throws Exception {
        var phy = new Properties();
        phy.load(new java.io.StringReader("backends=localJdbc\nbackend.localJdbc.config.supportedTransactions=at, saga\n"
                + "backend.localJdbc.config.idempotencyTable=my_requests\nbackend.localJdbc.config.datasourceUrl=jdbc:h2:mem:bindings\n"));
        var code = new LocalWiringCompiler(phy, new Properties(), new Properties())
                .members(new com.servpp.lang.emit.native_.AppWiringEmit.JdbcSources(), java.util.List.of(), "example");
        assertTrue(code, code.contains("java.util.List.of(\"at\", \"saga\"), \"my_requests\", \"saga_log\")"));
        assertTrue(code, code.contains("BACKEND_0.idempotencyTable()"));
        assertTrue(code, code.contains("BACKEND_0.sagaLogTable()"));
    }

    @Test public void rejectsUnsupportedTransactionBeforeInstallation() {
        var error = assertThrows(IllegalStateException.class, () ->
                compile("backends=localJdbc\nbackend.localJdbc.config.supportedTransactions=xa\n"));
        assertTrue(error.getMessage(), error.getMessage().contains("does not support at currentOrder"));
    }

    @Test public void generationRejectsInvalidCapabilityEvenWhenThereAreNoServices() {
        var error = assertThrows(IllegalStateException.class, () -> members(
                "backends=orders\nbackend.orders.adapter=localJdbc\nbackend.orders.config.supportedTransactions=at,foo\n", false));
        assertTrue(error.getMessage(), error.getMessage().contains("orders config supportedTransactions has unsupported values: foo"));
    }

    @Test public void enterpriseBackendsRequireAGenerationExtension() throws Exception {
        for (String feature : java.util.List.of("adapter=seata", "config.coordinator=dtm", "config.sagaImplementation=SEATA_SAGA")) {
            String phy = "backends=enterprise\nbackend.enterprise." + feature + "\n";
            var error = assertThrows(IllegalStateException.class, () -> members(phy, false));
            assertTrue(error.getMessage(), error.getMessage().contains("enterprise requires Enterprise"));
            assertTrue(members(phy, true).contains("BACKEND_0"));
        }
    }

    @Test public void sagaChecksNonAtomicServiceNameAndAtomicResourceId() throws Exception {
        String phy = "backends=localJdbc\nbackend.localJdbc.bindings=saga:placeOrder,saga:orderResource\n";
        var scenario = saga("SCENARIO", "placeOrder", "wrongResource");
        var atomic = saga("ATOMIC_UPDATE", "saveOrder", "orderResource");
        assertTrue(members(phy, false, scenario, atomic).contains("BACKEND_0"));
        var error = assertThrows(IllegalStateException.class,
                () -> members(phy.replace("saga:placeOrder", "saga:wrongResource"), false, scenario, atomic));
        assertTrue(error.getMessage(), error.getMessage().contains("not resolved for saga placeOrder"));
    }

    private com.servpp.lang.models.SppService saga(String kind, String name, String resource) {
        return new com.servpp.lang.models.SppService(name) {
            @Override public boolean hasLocalTxBody() { return true; }
            @Override public String getPhysicalBindingRequiredLiteral() { return "true"; }
            @Override public String getTransactionModeName() { return "SAGA"; }
            @Override public String getGeneratedServiceKindLiteral() { return kind; }
            @Override public String getDeploymentServiceName() { return name; }
            @Override public String getTransactionResourceIdLiteral() { return resource; }
        };
    }
}
