package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.ngr.LocalTxBody;
import com.servpp.service.repository.JdbcObjectSnapshotStoreTest;

/** NGR LocalTx (d): a callee running on the caller's LocalTx may only be bound to the local JDBC backend. */
public class LocalTxBodyBackendCheckTest {

    public static class LocalTxAtService extends JdbcObjectSnapshotStoreTest.PhysicalAtService implements LocalTxBody {
        @Override
        public void $bodyOf(com.servpp.service.ngr.LocalTx tx, Object[] arguments) {
            execute(arguments);
        }
    }

    public static class ExternalAdapter implements PhysicalBackendAdapter {
        @Override
        public Set<String> backendNames() {
            return Set.of("externalTx");
        }

        @Override
        public String implementationType() {
            return "external-tx";
        }
    }

    @Test
    public void localTxCalleeBoundToAnotherAdapterFailsInstall() {
        LocalGeneratedServiceRuntime runtime = runtime("backends=externalTx\nbackend.externalTx.bindings=at:currentOrder\n");
        runtime.registerPhysicalBackendAdapter(new ExternalAdapter());

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> install(runtime));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Service saveCurrentOrder runs on the local JDBC transaction (LocalTx) but at currentOrder is bound to"
                        + " physical backend externalTx adapter external-tx; only the localJdbc backend is supported"));
    }

    @Test
    public void localTxCalleeWithUnresolvedBackendFailsInstall() {
        LocalGeneratedServiceRuntime runtime = runtime("backends=externalTx\nbackend.externalTx.bindings=at:currentOrder\n");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> install(runtime));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Physical backend externalTx has no registered adapter for at currentOrder"));
    }

    @Test
    public void localTxCalleeOnLocalJdbcBackendInstallsUndecorated() {
        LocalGeneratedServiceRuntime runtime = runtime("backends=localJdbc\nbackend.localJdbc.bindings=at:currentOrder\n");

        install(runtime);

        assertTrue(DefaultServiceContainer.getInstance().getService("saveCurrentOrder") instanceof LocalTxAtService);
    }

    @Test
    public void localTxCalleeWithoutBackendsInstalls() {
        LocalGeneratedServiceRuntime runtime = runtime("");

        install(runtime);

        assertEquals(LocalTxAtService.class,
                DefaultServiceContainer.getInstance().getService("saveCurrentOrder").getClass());
    }

    @Test
    public void catalogLoadedAfterInstallChecksLocalTxCallees() {
        LocalGeneratedServiceRuntime runtime = runtime("");
        install(runtime);

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> runtime.loadPhysicalRuntimeCatalog(
                stream("backends=externalTx\nbackend.externalTx.bindings=at:currentOrder\n")));

        assertTrue(error.getMessage(), error.getMessage().contains("has no registered adapter for at currentOrder"));
    }

    private static LocalGeneratedServiceRuntime runtime(String catalog) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:localtx-backend-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, new ObjectMapper(), type -> null);
        runtime.loadPhysicalRuntimeCatalog(stream(catalog));
        return runtime;
    }

    private static void install(LocalGeneratedServiceRuntime runtime) {
        runtime.registerGeneratedServices(DefaultServiceContainer.getInstance(),
                stream("saveCurrentOrder=" + LocalTxAtService.class.getName() + "\n"));
    }

    private static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
