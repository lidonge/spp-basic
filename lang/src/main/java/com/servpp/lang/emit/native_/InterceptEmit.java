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
 * NGR seam (docs/ngr/extension-points.md). S5: b*p interception (bound technical services), trace, idempotency, scope metadata, response headers.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class InterceptEmit {
    private InterceptEmit() { }

    public static String getTraceMetadataJava(SppService self) {
        var source = self.sourceOf(self);
        if (source == null && self.implicitCrudTarget != null)
            source = self.sourceOf(self.implicitCrudTarget);
        String position = source == null ? "" : source.id();
        String level = self.declaringDomain == null ? "off" : self.declaringDomain.getRuleBlock().getPhysicalConfiguration().getOrDefault("executionTrace", "off");
        return "private final com.servpp.service.trace.TraceSite $sppTraceSite = new com.servpp.service.trace.TraceSite(" + "\"" + self.getDomainName() + "." + self.getFuncName() + "\", GeneratedServiceKind." + InterceptEmit.getGeneratedServiceKindLiteral(self) + ", \"" + position + "\", " + InterceptEmit.getServiceParameterNamesLiteral(self) + ", " + (self.getRequestSuffix() != null && !self.getRequestSuffix().isEmpty()) + ", Simple" + self.getName() + ".class);\n" + "@Override public com.servpp.service.trace.TraceSite sppTraceSite() { return $sppTraceSite; }\n" + "@Override public String sppTraceLevel() { return \"" + SppSourcePosition.escapeJava(level) + "\"; }\n";
    }

    public static String getTechnicalInterceptorMethods(SppService self) {
        if (self.technicalBindings.isEmpty())
            return "";
        return "    @Override\n    public com.servpp.service.technical.ServiceInterceptors getTechnicalInterceptors() {\n" + "        return com.servpp.service.technical.ServiceInterceptors.create(getClass().getClassLoader(), java.util.List.of(" + self.technicalBindings.stream().map(com.servpp.lang.models.app.TechnicalServices::javaBinding).collect(Collectors.joining(",\n            ")) + "));\n    }\n";
    }

    public static String getIdempotencyInvocationCondition(SppService self) {
        List<String> origins = new ArrayList<>();
        if (self.systemIdempotencyEnabled && self.updateEntry)
            origins.add("invocation.origin() == InvocationContext.Origin.SERVICE");
        if (self.systemDuplicateGuardEnabled && self.getType() == IConstance.CompilationUnitType.scenario && self.scopeItem != null && !self.scopeItem.getIdempotencyKeyPaths().isEmpty())
            origins.add("invocation.origin() == InvocationContext.Origin.USER");
        return "invocation.mode() == InvocationContext.Mode.REMOTE && (" + String.join(" || ", origins) + ")";
    }

    public static String getGeneratedServiceKindLiteral(SppService self) {
        if (self.getType() == IConstance.CompilationUnitType.scenario) {
            return "SCENARIO";
        }
        if (self.serviceType == IConstance.ServiceType.query) {
            return "ATOMIC_QUERY";
        }
        if (self.serviceType == IConstance.ServiceType.update) {
            return "ATOMIC_UPDATE";
        }
        if (self.serviceType == IConstance.ServiceType.check) {
            return "ATOMIC_CHECK";
        }
        if (self.serviceType == IConstance.ServiceType.calculate) {
            return "ATOMIC_CALCULATE";
        }
        return "UNKNOWN";
    }

    public static String getGeneratedServiceKindMethods(SppService self) {
        return "    @Override\n" + "    public GeneratedServiceKind getGeneratedServiceKind() {\n" + "        return GeneratedServiceKind." + InterceptEmit.getGeneratedServiceKindLiteral(self) + ";\n" + "    }\n\n" + InterceptEmit.getTechnicalInterceptorMethods(self);
    }

    public static String getScopeInputHeaderNameLiteral(SppService self) {
        return InterceptEmit.headerNameLiteral(self, self.scopeItem == null || self.scopeItem.getScopeDefine() == null ? null : self.scopeItem.getScopeDefine().getIn());
    }

    public static String getScopeOutputHeaderNameLiteral(SppService self) {
        return InterceptEmit.headerNameLiteral(self, self.scopeItem == null || self.scopeItem.getScopeDefine() == null ? null : self.scopeItem.getScopeDefine().getOut());
    }

    public static String getScopeLocalLiteral(SppService self) {
        return String.valueOf(self.scopeItem == null || self.scopeItem.isLocal());
    }

    public static String getScopeAsyncLiteral(SppService self) {
        return String.valueOf(self.scopeItem != null && self.scopeItem.isAsync());
    }

    public static String getIdempotencyKeyRequiredLiteral(SppService self) {
        return String.valueOf(self.requiresIdempotencyKey());
    }

    public static String getIdempotencyKeyFieldNameLiteral(SppService self) {
        if (self.scopeItem == null || self.scopeItem.getScopeDefine() == null || self.scopeItem.getScopeDefine().getIn() == null) {
            return "null";
        }
        String fieldName = self.scopeItem.getScopeDefine().getIn().getPreferredUniqueIdempotencyFieldName();
        if (fieldName == null || fieldName.isBlank()) {
            return "null";
        }
        return "\"" + fieldName + "\"";
    }

    public static String getDeclaredIdempotencyMethods(SppService self) {
        if (self.scopeItem == null || self.scopeItem.getIdempotencyKeyPaths().isEmpty())
            return "";
        String keys = self.scopeItem.getIdempotencyKeyPaths().stream().map(path -> "\"" + path + "\"").collect(Collectors.joining(",", "java.util.List.of(", ")"));
        return (self.scopeItem.getDuplicateWindow() == null ? "" : "    @Override public String getDuplicateWindow() { return \"" + self.scopeItem.getDuplicateWindow() + "\"; }\n") + "    @Override public java.util.List<String> getDeclaredIdempotencyKeyPaths() { return " + keys + "; }\n" + (self.scopeItem.getIdempotencyFactsPath() == null ? "" : "    @Override public String getDeclaredIdempotencyFactsPath() { return \"" + self.scopeItem.getIdempotencyFactsPath() + "\"; }\n") + "    @Override public java.util.List<String> getDeclaredIdempotencyFactsPaths() { return " + self.scopeItem.getIdempotencyFactsPaths().stream().map(path -> "\"" + path + "\"").collect(Collectors.joining(",", "java.util.List.of(", ")")) + "; }\n";
    }

    public static String getScopeMetadataMethods(SppService self) {
        return (self.scopeItem != null && self.scopeItem.isIrreversible() ? "    @Override public boolean isIrreversibleExternal() { return true; }\n" : "") + "    @Override public boolean isSystemIdempotencyEnabled() { return " + self.systemIdempotencyEnabled + "; }\n" + "    @Override public boolean isSystemDuplicateGuardEnabled() { return " + self.systemDuplicateGuardEnabled + "; }\n" + "    @Override public boolean isSystemPartialUpdateEnabled() { return " + self.systemPartialUpdateEnabled + "; }\n" + "    @Override public boolean isUpdateEntry() { return " + self.updateEntry + "; }\n" + InterceptEmit.getDeclaredIdempotencyMethods(self) + "    @Override\n" + "    public boolean isLocalScope() {\n" + "        return " + InterceptEmit.getScopeLocalLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public boolean isAsyncScope() {\n" + "        return " + InterceptEmit.getScopeAsyncLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public String getInputHeaderName() {\n" + "        return " + InterceptEmit.getScopeInputHeaderNameLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public String getOutputHeaderName() {\n" + "        return " + InterceptEmit.getScopeOutputHeaderNameLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public boolean requiresPhysicalBackendBinding() {\n" + "        return " + InterceptEmit.getPhysicalBindingRequiredLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public boolean requiresIdempotencyKey() {\n" + "        return " + InterceptEmit.getIdempotencyKeyRequiredLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public String getIdempotencyKeyFieldName() {\n" + "        return " + InterceptEmit.getIdempotencyKeyFieldNameLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public java.util.List<String> getServiceParameterNames() {\n" + "        return " + InterceptEmit.getServiceParameterNamesLiteral(self) + ";\n" + "    }\n\n" + "    @Override\n" + "    public java.util.List<String> getServiceContextParameterNames() {\n" + "        return " + InterceptEmit.getServiceContextParameterNamesLiteral(self) + ";\n" + "    }\n\n";
    }

    public static String getServiceParameterNamesLiteral(SppService self) {
        if (self.serviceBody == null || self.serviceBody.getSppLocalVarList().isEmpty()) {
            return "java.util.List.of()";
        }
        return self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getParticipantWireName).map(name -> "\"" + name + "\"").collect(Collectors.joining(", ", "java.util.List.of(", ")"));
    }

    public static String getServiceContextParameterNamesLiteral(SppService self) {
        if (self.serviceBody == null || self.serviceBody.getSppLocalVarList().isEmpty()) {
            return "java.util.List.of()";
        }
        return self.serviceBody.getSppLocalVarList().stream().filter(SppLocalVar::isContextParameter).map(SppLocalVar::getParticipantWireName).map(name -> "\"" + name + "\"").collect(Collectors.joining(", ", "java.util.List.of(", ")"));
    }

    public static String getPhysicalBindingRequiredLiteral(SppService self) {
        return String.valueOf(self.scopeItem != null && self.scopeItem.isLocal() && (self.getTransactionResourceIdDeclaredInApp() || "SAGA".equals(TxEmit.getTransactionModeName(self))));
    }

    public static String headerNameLiteral(SppService self, AppHeader header) {
        if (header == null || header.getName() == null || header.getName().isBlank()) {
            return "null";
        }
        return "\"" + header.getName() + "\"";
    }

    public static String getResponseHeaderImports(SppService self) {
        AppHeader out = self.getOutHeader();
        if (out == null || !InterceptEmit.hasResponseHeaderDefaults(self, out)) {
            return "";
        }
        return "import " + self.getBasePackage() + "." + self.getDomainName() + ".model." + self.toJavaTypeName(out.getName()) + ";\n";
    }

    public static String getResponseHeaderInitialization(SppService self) {
        AppHeader out = self.getOutHeader();
        if (out == null || !InterceptEmit.hasResponseHeaderDefaults(self, out)) {
            return "";
        }
        StringBuilder initialization = new StringBuilder();
        initialization.append("        ret.appHeader(new ").append(self.toJavaTypeName(out.getName())).append("()");
        for (SppExtendField field : out.getSppExtendFields()) {
            if (field.getDefaultValue() == null || field.getDefaultValue().isBlank()) {
                continue;
            }
            initialization.append(".").append(field.getName()).append("(").append(field.getDefaultValue()).append(")");
        }
        initialization.append(");\n");
        return initialization.toString();
    }

    public static boolean hasResponseHeaderDefaults(SppService self, AppHeader header) {
        for (SppExtendField field : header.getSppExtendFields()) {
            if (field.getDefaultValue() != null && !field.getDefaultValue().isBlank()) {
                return true;
            }
        }
        return false;
    }
}
