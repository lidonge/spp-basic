package com.servpp.lang.emit.native_;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.lang.models.app.ScopeItem;
import com.servpp.lang.models.app.SppExtendField;
import com.servpp.lang.models.app.StringCollation;
import com.servpp.lang.models.app.expr.IAssignOperation;
import com.servpp.lang.models.app.expr.IExpression;
import com.servpp.lang.models.app.expr.IJavaStatement;
import com.servpp.lang.models.app.expr.IOperationExpression;
import com.servpp.lang.models.app.expr.Literal;
import com.servpp.lang.models.app.expr.Reference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.servpp.lang.models.*;
import com.servpp.lang.models.SppService.*;

/**
 * NGR seam (docs/ngr/extension-points.md). S6: saga, compensation, remote compensation, TCC, remote/backend emission.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 *
 * Owner decision 12-12: the Community native target is single-process. Distributed features (TCC, APP compensation
 * rules, remote or asynchronous scopes) are rejected at generation time, like the Spring Boot and TypeScript targets;
 * Enterprise regenerates them later.
 */
public final class DistEmit {
    private DistEmit() { }

    public static String getScenarioServiceInterfaces(SppService self) {
        List<String> interfaces = new ArrayList<>();
        if (self.hasSagaTransactionCallServices()) {
            interfaces.add("SagaTransactionCallProvider");
        }
        interfaces.add("ScopeMetadataProvider");
        interfaces.add("GeneratedServiceKindProvider");
        return " implements " + String.join(", ", interfaces);
    }

    public static String getSagaTransactionCallImports(SppService self) {
        if (!self.hasSagaTransactionCallServices()) {
            return "";
        }
        return "import java.util.List;\n" + "import com.servpp.service.runtime.SagaTransactionCallProvider;\n";
    }

    public static String getSagaTransactionCallMethods(SppService self) {
        List<String> serviceNames = self.getSagaTransactionCallServiceNames();
        if (serviceNames.isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getSagaTransactionCallServiceNames() {\n");
        method.append("        return List.of(");
        for (int i = 0; i < serviceNames.size(); i++) {
            if (i > 0) {
                method.append(", ");
            }
            method.append("\"").append(serviceNames.get(i)).append("\"");
        }
        method.append(");\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public static void collectSagaTransactionCallServiceNames(SppService self, List<IServiceBodyStatement> statements, boolean insideTransaction, Set<String> names, Set<SppService> delegates) {
        if (statements == null) {
            return;
        }
        for (IServiceBodyStatement statement : statements) {
            if (statement instanceof SppServiceCall serviceCall) {
                DistEmit.collectSagaTransactionCallServiceNames(self, serviceCall.getGuardStatements(), insideTransaction, names, delegates);
                if (insideTransaction && serviceCall.getCallee() != null) {
                    names.add(serviceCall.getCallee().getFuncName());
                } else if (self.scopeItem != null && self.scopeItem.getTransactionType() == IConstance.TransactionType.saga && serviceCall.getCallee() instanceof SppScenario callee && callee.getScopeItem() != null && callee.getScopeItem().isLocal() && delegates.add(callee)) {
                    DistEmit.collectSagaTransactionCallServiceNames(self, callee.getServiceBody().getSppServiceCallList(), false, names, delegates);
                }
            } else if (statement instanceof TransactionBlock transactionBlock) {
                DistEmit.collectSagaTransactionCallServiceNames(self, transactionBlock.getTransactionCallList(), true, names, delegates);
            } else if (statement instanceof ExecuteBlock executeBlock) {
                DistEmit.collectSagaTransactionCallServiceNames(self, executeBlock.getExecuteCallList(), insideTransaction, names, delegates);
            }
        }
    }

    /** Generation-time diagnostics for constructs the Community native target does not generate. */
    public static List<String> communityDiagnostics(SppDomain domain) {
        List<String> errors = new ArrayList<>();
        for (SppCompilationUnit unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppService service) || service.getScopeItem() == null) continue;
            ScopeItem scope = service.getScopeItem();
            String at = " on " + service.getFuncName();
            if (!scope.isLocal())
                errors.add("Community native target does not generate remote scope" + at + " (Enterprise feature)");
            if (scope.isAsync())
                errors.add("Community native target does not generate async scope" + at + " (Enterprise feature)");
            if (scope.hasCompensationServices() || scope.hasRemoteCompensationServices())
                errors.add("Community native target does not generate APP compensation rules" + at + " (Enterprise feature)");
            if (scope.hasTccLifecycleServices() || scope.hasTccReservationRules()
                    || scope.getTransactionType() == IConstance.TransactionType.tcc)
                errors.add("Community native target does not generate TCC" + at + " (Enterprise feature)");
        }
        // S6: PHY backends that hand transactions to a cross-process engine (DTM, Seata, Seata Saga) or keep TCC branch
        // and reservation stores. The engines and stores run only in Enterprise.
        for (var backend : domain.getRuleBlock().getAppPhysicalBackends()) {
            var config = backend.getConfiguration();
            if ("seata".equals(backend.getAdapterName()))
                errors.add("Community native target does not generate PHY adapter seata (Seata AT) on backend " + backend.getName()
                        + " (Enterprise feature)");
            String coordinator = config.get("coordinator") == null ? "" : String.valueOf(config.get("coordinator")).trim();
            if (!coordinator.isEmpty() && !"native".equalsIgnoreCase(coordinator)
                    && !TransactionCoordinatorEmit.claimed(domain, backend))
                errors.add("Community native target does not generate transaction coordinator " + coordinator
                        + " on PHY backend " + backend.getName() + " (Enterprise feature)");
            for (String key : List.of("sagaImplementation", "sagaCoordinatorClass", "tccBranchStore", "tccReservationStore",
                    "tccBranchTable", "tccReservationTable", "tccReservationTtlMillis"))
                if (config.containsKey(key))
                    errors.add("Community native target does not generate PHY " + key + " on backend " + backend.getName()
                            + " (Enterprise feature)");
        }
        for (var store : domain.getRuleBlock().getAppQuantumStoreAdapters())
            if ("tccObjectStore".equals(store.getAdapterName()))
                errors.add("Community native target does not generate PHY quantumStore adapter tccObjectStore (TCC) on "
                        + store.getName() + " (Enterprise feature)");
        return errors;
    }
}
