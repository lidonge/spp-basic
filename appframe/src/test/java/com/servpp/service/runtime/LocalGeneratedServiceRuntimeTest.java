package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import com.servpp.service.Service;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.QuantumConservationRecord;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.transaction.SagaExecutionScope;
import com.servpp.service.transaction.SagaRecoveryScanResult;
import com.servpp.service.transaction.SagaTransactionGroupManager;
import com.servpp.service.transaction.TransactionContext;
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


    @Test
    public void tccReservationMissingBindingActionsDescribePhysicalClosureSteps() {
        assertEquals("bindReservationSourceQuantumStore",
                LocalGeneratedServiceRuntime.tccReservationMissingBindingActions("sourcePhysicalQuantumStore"));
        assertEquals("bindReservationTargetAppDdlRepository",
                LocalGeneratedServiceRuntime.tccReservationMissingBindingActions("targetAppDdlRepository"));
        assertEquals("promoteReservationTargetToAppDdlPlatformColumn",
                LocalGeneratedServiceRuntime.tccReservationMissingBindingActions("targetAppDdlPlatformColumn"));
        assertEquals("closeQuantumToAppDdlPlatformColumnReservation",
                LocalGeneratedServiceRuntime.tccReservationMissingBindingActions(
                        "quantumToAppDdlPlatformColumnReservation"));
        assertEquals("resolveTccReservationPhysicalBinding",
                LocalGeneratedServiceRuntime.tccReservationMissingBindingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.tccReservationMissingBindingActions(""));
    }

    @Test
    public void objectRepositoryMissingActionsDescribeAppDdlClosureSteps() {
        assertEquals("bindObjectRepositoryToAppDdl",
                LocalGeneratedServiceRuntime.objectRepositoryMissingActions("appDdlRepository"));
        assertEquals("pushObjectRepositoryKeyColumnsToAppDdl",
                LocalGeneratedServiceRuntime.objectRepositoryMissingActions("appDdlColumnPushdown"));
        assertEquals("resolveObjectRepositoryPhysicalBinding",
                LocalGeneratedServiceRuntime.objectRepositoryMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.objectRepositoryMissingActions(""));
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

    @Test
    public void transactionRetentionMissingActionsDescribeRetentionClosureSteps() {
        assertEquals("configureTransactionRetentionMillisByService",
                LocalGeneratedServiceRuntime.transactionRetentionMissingActions("serviceRetentionMillis"));
        assertEquals("configureTransactionRetentionMillisByResource",
                LocalGeneratedServiceRuntime.transactionRetentionMissingActions("resourceRetentionMillis"));
        assertEquals("configureTransactionArchiveRetentionMillisByResource",
                LocalGeneratedServiceRuntime.transactionRetentionMissingActions("resourceArchiveRetentionMillis"));
        assertEquals("createTransactionRetentionExecutionPlan",
                LocalGeneratedServiceRuntime.transactionRetentionMissingActions("execution"));
        assertEquals("createTransactionArchiveRetentionExecutionPlan",
                LocalGeneratedServiceRuntime.transactionRetentionMissingActions("archiveExecution"));
        assertEquals("configureTransactionSnapshotRetentionRepository",
                LocalGeneratedServiceRuntime.transactionRetentionMissingActions("retentionPhysicalConfig"));
        assertEquals("resolveTransactionSnapshotRetentionBinding",
                LocalGeneratedServiceRuntime.transactionRetentionMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.transactionRetentionMissingActions(""));
    }

    @Test
    public void appDdlTablePlatformMissingActionsDescribeTableClosureSteps() {
        assertEquals("promoteAppDdlPrimaryKeyToPlatformColumn",
                LocalGeneratedServiceRuntime.appDdlTablePlatformMissingActions("platformPrimaryKey"));
        assertEquals("promoteAppDdlIndexToPlatformColumn",
                LocalGeneratedServiceRuntime.appDdlTablePlatformMissingActions("platformIndex"));
        assertEquals("declareAppDdlPlatformColumn",
                LocalGeneratedServiceRuntime.appDdlTablePlatformMissingActions("platformColumn"));
        assertEquals("resolveAppDdlPlatformBinding",
                LocalGeneratedServiceRuntime.appDdlTablePlatformMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.appDdlTablePlatformMissingActions(""));
    }

    @Test
    public void physicalBackendMissingActionsDescribeAssignmentClosureSteps() {
        assertEquals("bindServiceToPhysicalBackend",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("assignmentResolution"));
        assertEquals("registerPhysicalBackendAdapter",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("adapterAvailability"));
        assertEquals("enableBackendTransactionSupport",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("transactionSupport"));
        assertEquals("bindServiceToPhysicalBackend",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("unresolved"));
        assertEquals("registerPhysicalBackendAdapter",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("adapterUnavailable"));
        assertEquals("enableBackendTransactionSupport",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("unsupportedTransaction"));
        assertEquals("configureLocalJdbcDatasource",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("localJdbcDatasource"));
        assertEquals("configureSeataApplicationId",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("seataApplicationId"));
        assertEquals("resolvePhysicalBackendBinding",
                LocalGeneratedServiceRuntime.physicalBackendMissingActions("physicalBackendBinding"));
        assertEquals("-", LocalGeneratedServiceRuntime.physicalBackendMissingActions(""));
    }

    @Test
    public void repositoryAdapterMissingActionsDescribePhysicalRepositorySteps() {
        assertEquals("configureJdbcObjectRepositoryAdapter",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("jdbcObjectRepository"));
        assertEquals("configureJsonSnapshotRepositoryAdapter",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("jsonSnapshotStore"));
        assertEquals("configureReferenceRepositoryAdapter",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("referenceStore"));
        assertEquals("enableRepositoryAppDdlTables",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("appDdlRepository"));
        assertEquals("configureRepositoryStorageTable",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("storageTable"));
        assertEquals("configureRepositoryTransactionHistoryTable",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("transactionHistoryTable"));
        assertEquals("configureRepositoryTransactionArchiveTable",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("transactionArchiveTable"));
        assertEquals("configureRepositoryDatasource",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("datasource"));
        assertEquals("configureRepositoryDriver",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("driver"));
        assertEquals("resolveRepositoryAdapterPhysicalBinding",
                LocalGeneratedServiceRuntime.repositoryAdapterMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.repositoryAdapterMissingActions(""));
    }

    @Test
    public void repositoryQueryMissingActionsDescribeAppDdlQueryClosureSteps() {
        assertEquals("declareRepositoryQueryAppDdlIndex",
                LocalGeneratedServiceRuntime.repositoryQueryMissingActions("appDdlIndexCoverage"));
        assertEquals("deriveRepositoryForeignKeyQueryFromAppDdl",
                LocalGeneratedServiceRuntime.repositoryQueryMissingActions("appDdlForeignKeyQuery"));
        assertEquals("deriveRepositoryFromAppDdl+pushRepositoryColumnsToAppDdl+clearRepositoryEscapeHatch",
                LocalGeneratedServiceRuntime.repositoryQueryMissingActions("replacementReady"));
        assertEquals("closeRepositoryQueryAppDdlSemantics",
                LocalGeneratedServiceRuntime.repositoryQueryMissingActions("appDdlRepositoryQueryClosure"));
        assertEquals("resolveRepositoryQuerySemanticBinding",
                LocalGeneratedServiceRuntime.repositoryQueryMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.repositoryQueryMissingActions(""));
    }

    @Test
    public void idempotencyMissingActionsDescribeRuntimeClosureSteps() {
        assertEquals("declareIdempotencyKeyInAppHeader",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("key"));
        assertEquals("bindIdempotentServiceToPhysicalBackend",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("physicalBinding"));
        assertEquals("registerIdempotencyPhysicalAdapter",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("adapterUnavailable"));
        assertEquals("enableAdapterTransactionSupport",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("unsupportedTransaction"));
        assertEquals("configureIdempotencyStoreName",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("storeName"));
        assertEquals("configureIdempotencyTableName",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("tableName"));
        assertEquals("configureIdempotencyDatasource",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("datasource"));
        assertEquals("configureIdempotencyDriver",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("driver"));
        assertEquals("completeServiceInternalIdempotencyContract",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("serviceInternalIdempotency"));
        assertEquals("configureFrameworkIdempotencyRuntimeStore",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("runtimeStore"));
        assertEquals("resolveIdempotencyRuntimeBinding",
                LocalGeneratedServiceRuntime.idempotencyMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.idempotencyMissingActions(""));
    }

    @Test
    public void quantumStoreMissingActionsDescribePhysicalQuantumSteps() {
        assertEquals("bindQuantumAttributesToPhysicalStore",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("attributeBacked"));
        assertEquals("configureJdbcQuantumStoreAdapter",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("jdbcQuantum"));
        assertEquals("configureQuantumStoreDatasource",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("datasource"));
        assertEquals("configureQuantumStoreDriver",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("driver"));
        assertEquals("configureQuantumJournalStore",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("journalStore"));
        assertEquals("configureQuantumJournalTable",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("journalTable"));
        assertEquals("configureQuantumValueTable",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("valueTable"));
        assertEquals("bindQuantumStoreToPhysicalBackend",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("backendBinding"));
        assertEquals("resolveQuantumStorePhysicalBinding",
                LocalGeneratedServiceRuntime.quantumStoreMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.quantumStoreMissingActions(""));
    }

    @Test
    public void currentContextMissingActionsDescribeSagaCurrentClosureSteps() {
        assertEquals("bindCurrentContextToSingleSagaParameter",
                LocalGeneratedServiceRuntime.currentContextMissingActions("resolvedFromSagaParameter"));
        assertEquals("disambiguateCurrentContextSagaParameter",
                LocalGeneratedServiceRuntime.currentContextMissingActions("ambiguousSagaParameter"));
        assertEquals("deriveCurrentContextKeyFromAppDdl",
                LocalGeneratedServiceRuntime.currentContextMissingActions("appDdlDerived"));
        assertEquals("pushCurrentContextObjectKeyToAppDdl",
                LocalGeneratedServiceRuntime.currentContextMissingActions("appDdlObjectKeyPushdown"));
        assertEquals("resolveCurrentSnapshotContextBinding",
                LocalGeneratedServiceRuntime.currentContextMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.currentContextMissingActions(""));
    }

    @Test
    public void sagaTransactionCallMissingActionsDescribeRecoveryClosureSteps() {
        assertEquals("registerSagaTargetService",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("registeredTarget"));
        assertEquals("makeTargetLocalAtomicUpdate",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("localAtomicUpdateTarget"));
        assertEquals("declareSnapshotArgumentRecovery",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("argumentSnapshot"));
        assertEquals("persistArgumentRecoveryEvidence",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("argumentRecoveryEvidence"));
        assertEquals("persistRollbackRecoveryEvidence",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("rollbackRecoveryEvidence"));
        assertEquals("closeSagaRecoveryEvidence",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("recoveryEvidenceClosure"));
        assertEquals("declareSnapshotArgumentRecovery",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("currentOnlyRecoveryEvidence"));
        assertEquals("declareSnapshotArgumentRecovery",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions(
                        "currentSnapshotCannotReplaceArgumentRecovery"));
        assertEquals("resolveSagaTransactionCallBinding",
                LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.sagaTransactionCallMissingActions(""));
    }

    @Test
    public void compensationEvidenceMissingActionsDescribeObjectRecoveryClosureSteps() {
        assertEquals("declareCompensationArgumentRecoveryEvidence",
                LocalGeneratedServiceRuntime.compensationEvidenceMissingActions("targetRecoveryEvidence"));
        assertEquals("deriveCompensationEvidenceFromAppDdl",
                LocalGeneratedServiceRuntime.compensationEvidenceMissingActions("appDdlDerivedEvidence"));
        assertEquals("pushCompensationEvidenceObjectKeyToAppDdl",
                LocalGeneratedServiceRuntime.compensationEvidenceMissingActions("appDdlObjectKeyPushdown"));
        assertEquals("resolveCompensationEvidenceBinding",
                LocalGeneratedServiceRuntime.compensationEvidenceMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.compensationEvidenceMissingActions(""));
    }

    @Test
    public void snapshotMissingActionsDescribeObjectKeyPushdownSteps() {
        assertEquals("pushSnapshotKeyToAppDdl",
                LocalGeneratedServiceRuntime.snapshotMissingActions("businessObjectAppDdlKeyPushdown"));
        assertEquals("pushSnapshotKeyToAppDdl",
                LocalGeneratedServiceRuntime.snapshotMissingActions("recoveryEvidenceAppDdlKeyPushdown"));
        assertEquals("resolveSnapshotBinding",
                LocalGeneratedServiceRuntime.snapshotMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.snapshotMissingActions(""));
    }

    @Test
    public void recoveryWorkItemMissingActionsDescribeOperationalClosureSteps() {
        assertEquals("declareSupportedRecoveryDecisions",
                LocalGeneratedServiceRuntime.recoveryWorkItemMissingActions("supportedDecisions"));
        assertEquals("exposeManualRecoveryEndpoint",
                LocalGeneratedServiceRuntime.recoveryWorkItemMissingActions("manualRecoveryEndpoint"));
        assertEquals("configureRecoveryScheduler",
                LocalGeneratedServiceRuntime.recoveryWorkItemMissingActions("schedulerConfiguration"));
        assertEquals("resolveRecoveryWorkItemBinding",
                LocalGeneratedServiceRuntime.recoveryWorkItemMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.recoveryWorkItemMissingActions(""));
    }

    @Test
    public void recoveryDeploymentMissingActionsDescribeRecoveryPlanClosureSteps() {
        assertEquals("enableTccRecoveryDeployment",
                LocalGeneratedServiceRuntime.recoveryDeploymentMissingActions("TCC"));
        assertEquals("enableRemoteCompensationRecoveryDeployment",
                LocalGeneratedServiceRuntime.recoveryDeploymentMissingActions("REMOTE_COMPENSATION"));
        assertEquals("resolveRecoveryDeploymentBinding",
                LocalGeneratedServiceRuntime.recoveryDeploymentMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.recoveryDeploymentMissingActions(""));
    }

    @Test
    public void remoteServiceMissingActionsDescribeReferenceAndExternalClosureSteps() {
        assertEquals("declarePhysicalRemoteAdapter",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("physicalRemote"));
        assertEquals("bindObjectRepositoryRemoteAdapter",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("referenceRemote"));
        assertEquals("declareReferenceRemoteObjectKey",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("referenceObjectKey"));
        assertEquals("bindReferenceRemoteObjectRepository",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("referenceRepositoryBinding"));
        assertEquals("enableReferenceRemoteAppDdlRepository",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("referenceRepositoryAppDdl"));
        assertEquals("configureReferenceRemoteStorageTable",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("referenceRepositoryStorage"));
        assertEquals("configureReferenceRemoteDatasource",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("referenceRepositoryDatasource"));
        assertEquals("configureReferenceRemoteDriver",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("referenceRepositoryDriver"));
        assertEquals("replaceReferenceRemoteAdapter+bindExternalDomainAdapter",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("realExternalRemote"));
        assertEquals("resolveRemoteServicePhysicalBinding",
                LocalGeneratedServiceRuntime.remoteServiceMissingActions("unknown"));
        assertEquals("", LocalGeneratedServiceRuntime.remoteServiceMissingActions(""));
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
