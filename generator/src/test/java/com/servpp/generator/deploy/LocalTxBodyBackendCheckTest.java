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

    @Test public void rejectsUnsupportedTransactionBeforeInstallation() {
        var error = assertThrows(IllegalStateException.class, () ->
                compile("backends=localJdbc\nbackend.localJdbc.config.supportedTransactions=xa\n"));
        assertTrue(error.getMessage(), error.getMessage().contains("does not support at currentOrder"));
    }
}
