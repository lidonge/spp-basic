package com.servpp.generator.deploy;

import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

/** A-433. Check the binding before a generated LocalTx body can be installed. */
public class LocalTxBodyBackendCheckTest {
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
}
