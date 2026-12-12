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
 */
public final class DistEmit {
    private DistEmit() { }

    public static String getTccParticipantImports(SppService self) {
        return self.isTccService() && self.getQuantumServiceAttributes().isEmpty() ? "import com.servpp.service.transaction.DefaultTccTransactionParticipant;\n" + "import com.servpp.service.transaction.TransactionParticipant;\n" + DistEmit.getTccLifecycleRuleProviderImport(self) + DistEmit.getTccReservationRuleProviderImport(self) : "";
    }

    public static String getTccLifecycleRuleProviderImport(SppService self) {
        return self.hasTccLifecycleServices() ? "import com.servpp.service.transaction.TccLifecycleRuleProvider;\n" : "";
    }

    public static String getTccReservationRuleProviderImport(SppService self) {
        return self.hasTccReservationRules() ? "import com.servpp.service.transaction.TccReservationRule;\n" + "import com.servpp.service.transaction.TccReservationRuleProvider;\n" + "import java.util.List;\n" : "";
    }

    public static String getTccTransactionParticipantMethod(SppService self) {
        if (!self.isTccService() || !self.getQuantumServiceAttributes().isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public TransactionParticipant getTransactionParticipant() {\n");
        method.append("        return new DefaultTccTransactionParticipant(getTransactionResourceId(), getName())");
        if (self.scopeItem != null && self.scopeItem.hasTccLifecycleServices()) {
            method.append("\n").append("                .confirmWithService(\"").append(self.scopeItem.getTccConfirmServiceName()).append("\")\n").append("                .cancelWithService(\"").append(self.scopeItem.getTccCancelServiceName()).append("\")");
        }
        method.append(";\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public static String getTccLifecycleInterface(SppService self) {
        StringBuilder interfaces = new StringBuilder();
        if (self.hasTccLifecycleServices()) {
            interfaces.append(", TccLifecycleRuleProvider");
        }
        if (self.hasTccReservationRules()) {
            interfaces.append(", TccReservationRuleProvider");
        }
        return interfaces.toString();
    }

    public static String getTccLifecycleRuleMethods(SppService self) {
        if (!self.hasTccLifecycleServices()) {
            return "";
        }
        return "    @Override\n" + "    public String getTccConfirmServiceName() {\n" + "        return \"" + self.scopeItem.getTccConfirmServiceName() + "\";\n" + "    }\n\n" + "    @Override\n" + "    public String getTccCancelServiceName() {\n" + "        return \"" + self.scopeItem.getTccCancelServiceName() + "\";\n" + "    }\n\n";
    }

    public static String getTccReservationRuleMethods(SppService self) {
        if (!self.hasTccReservationRules()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<TccReservationRule> getTccReservationRules() {\n");
        method.append("        return List.of(\n");
        List<com.servpp.lang.models.app.TccReservationRule> rules = self.scopeItem.getTccReservationRules();
        for (int i = 0; i < rules.size(); i++) {
            com.servpp.lang.models.app.TccReservationRule rule = rules.get(i);
            method.append("                new TccReservationRule(\"").append(rule.sourceAttributeId()).append("\", \"").append(rule.reservationAttributeId()).append("\")");
            if (i < rules.size() - 1) {
                method.append(",");
            }
            method.append("\n");
        }
        method.append("        );\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public static String getCompensationImports(SppService self) {
        if (!self.hasCompensationServices()) {
            return "";
        }
        return ((self.hasObjectSnapshotRules() || self.hasRepositoryHydrationRules()) ? "" : "import java.util.List;\n") + "import com.servpp.service.transaction.CompensationRuleProvider;\n";
    }

    public static String getCompensationInterface(SppService self) {
        return self.hasCompensationServices() ? ", CompensationRuleProvider" : "";
    }

    public static String getCompensationScenarioInterface(SppService self) {
        return self.hasCompensationServices() ? " implements CompensationRuleProvider" : "";
    }

    public static String getRemoteCompensationImports(SppService self) {
        if (!self.hasRemoteCompensationServices()) {
            return "";
        }
        return "import com.servpp.service.runtime.RemoteCompensationRuleProvider;\n" + "import java.util.List;\n";
    }

    public static String getRemoteCompensationInterface(SppService self) {
        return self.hasRemoteCompensationServices() ? ", RemoteCompensationRuleProvider" : "";
    }

    public static String getScenarioServiceInterfaces(SppService self) {
        List<String> interfaces = new ArrayList<>();
        if (self.hasCompensationServices()) {
            interfaces.add("CompensationRuleProvider");
        }
        if (self.hasSagaTransactionCallServices()) {
            interfaces.add("SagaTransactionCallProvider");
        }
        interfaces.add("ScopeMetadataProvider");
        interfaces.add("GeneratedServiceKindProvider");
        return " implements " + String.join(", ", interfaces);
    }

    public static String getCompensationServiceNamesMethod(SppService self) {
        if (!self.hasCompensationServices()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getCompensationServiceNames() {\n");
        method.append("        return List.of(");
        List<String> serviceNames = self.scopeItem.getCompensationServiceNames();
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

    public static String getRemoteCompensationServiceNamesMethod(SppService self) {
        if (!self.hasRemoteCompensationServices()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getRemoteCompensationServiceNames() {\n");
        method.append("        return List.of(");
        List<String> serviceNames = self.scopeItem.getRemoteCompensationServiceNames();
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

    public static String getSagaTransactionCallImports(SppService self) {
        if (!self.hasSagaTransactionCallServices()) {
            return "";
        }
        return (self.hasCompensationServices() ? "" : "import java.util.List;\n") + "import com.servpp.service.runtime.SagaTransactionCallProvider;\n";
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
}
