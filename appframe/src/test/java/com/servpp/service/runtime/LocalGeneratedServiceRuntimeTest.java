package com.servpp.service.runtime;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.servpp.service.Service;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionalService;

public class LocalGeneratedServiceRuntimeTest {


    @Test
    public void roleParticipantCatalogRejectsPerformerCountMismatch() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadRoleParticipantPlans(new ByteArrayInputStream(("roleParticipant.count=1\n"
                        + "roleParticipant.0.roleType=Inventory\n"
                        + "roleParticipant.0.performerTypes=Store,Goods\n"
                        + "roleParticipant.0.performerCount=1\n"
                        + "roleParticipant.0.jointPerformer=true\n")
                        .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.performerCount"
                        + " must match performerTypes size 2, but was 1"));
    }

    @Test
    public void roleParticipantCatalogRejectsInvalidJointPerformerFlag() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadRoleParticipantPlans(new ByteArrayInputStream(("roleParticipant.count=1\n"
                        + "roleParticipant.0.roleType=Inventory\n"
                        + "roleParticipant.0.performerTypes=Store,Goods\n"
                        + "roleParticipant.0.performerCount=2\n"
                        + "roleParticipant.0.jointPerformer=maybe\n")
                        .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "roleParticipant.0.jointPerformer must be true or false, but was maybe"));
    }



    private static final class FakeSagaService
            implements Service, TransactionalService {
        @Override
        public Object execute(Object... role) {
            return null;
        }

        @Override
        public String getName() {
            return "submitOrder";
        }

        @Override
        public String getTransactionResourceId() {
            return "salesOrder";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.SAGA;
        }
    }

    private static JdbcDataSource h2DataSource() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:local-runtime-test-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    private static class ThreeAttributeQuantumService implements Service, TransactionalService,
            QuantumServiceMetadataProvider, GeneratedServiceKindProvider {
        public Ledger rebalance(Ledger ledger) {
            return ledger;
        }

        @Override
        public Object execute(Object... role) {
            return role == null || role.length == 0 ? null : role[0];
        }

        @Override
        public String getName() {
            return "rebalance";
        }

        @Override
        public String getTransactionResourceId() {
            return "ledgerAccounting";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.QUANTUM;
        }

        @Override
        public List<String> getQuantumAttributeIds() {
            return List.of("Ledger.available", "Ledger.reserved", "Ledger.captured");
        }

        @Override
        public GeneratedServiceKind getGeneratedServiceKind() {
            return GeneratedServiceKind.ATOMIC_UPDATE;
        }
    }

    private static class PolymorphicInventoryService implements Service, ScopeMetadataProvider {
        public Inventory submit(Inventory inventory) {
            return inventory;
        }

        @Override
        public Object execute(Object... role) {
            return role == null || role.length == 0 ? null : role[0];
        }

        @Override
        public String getName() {
            return "submit";
        }

        @Override
        public boolean isLocalScope() {
            return true;
        }

        @Override
        public String getInputHeaderName() {
            return null;
        }

        @Override
        public String getOutputHeaderName() {
            return null;
        }

        @Override
        public List<String> getServiceParameterNames() {
            return List.of("inventory");
        }
    }

    private static class Inventory {
    }

    private static class Ledger {
    }

    private record Store(String name) {
        public String getName() {
            return name;
        }
    }

    private record Warehouse(String code) {
        public String getCode() {
            return code;
        }
    }

    private record Goods(String skuId) {
        public String getSkuId() {
            return skuId;
        }
    }
}
