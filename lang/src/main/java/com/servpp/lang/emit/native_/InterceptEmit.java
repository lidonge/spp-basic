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
import com.servpp.lang.models.app.TechnicalServices;

/**
 * NGR seam (docs/ngr/extension-points.md). S5: b*p interception (bound technical services), trace, idempotency, scope metadata, response headers.
 * Interception is generated, not assembled: each APP-bound technical service is constructed directly in the service
 * class, each hook is a direct call, and a service without a binding gets none of this code.
 */
public final class InterceptEmit {
    private InterceptEmit() { }

    public static String getTraceMetadataJava(SppService self) {
        var source = self.sourceOf(self);
        if (source == null && self.implicitCrudTarget != null)
            source = self.sourceOf(self.implicitCrudTarget);
        String position = source == null ? "" : source.id();
        String level = self.declaringDomain == null ? "off" : self.declaringDomain.getRuleBlock().getPhysicalConfiguration().getOrDefault("executionTrace", "off");
        return "private final com.servpp.service.trace.TraceSite $sppTraceSite = new com.servpp.service.trace.TraceSite(" + "\"" + self.getDomainName() + "." + self.getFuncName() + "\", GeneratedServiceKind." + InterceptEmit.getGeneratedServiceKindLiteral(self) + ", \"" + position + "\", " + InterceptEmit.getServiceParameterNamesLiteral(self) + ", " + (self.getRequestSuffix() != null && !self.getRequestSuffix().isEmpty()) + ", Simple" + self.getName() + ".class);\n" + "@Override public com.servpp.service.trace.TraceSite sppTraceSite() { return $sppTraceSite; }\n" + "@Override public String sppTraceLevel() { return " + AppWiringEmit.physicalValue(level) + "; }\n";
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
        return "    private static final GeneratedServiceKind $SPP_KIND = GeneratedServiceKind." + InterceptEmit.getGeneratedServiceKindLiteral(self) + ";\n\n" + "    @Override\n" + "    public GeneratedServiceKind getGeneratedServiceKind() {\n" + "        return $SPP_KIND;\n" + "    }\n\n";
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

    public static String frameMembers(SppService service) {
        return frameMembers(service, "getName()", "GeneratedServiceKind.", InterceptEmit::configuredHook);
    }

    public static String frameMembers(SppService service, String serviceName, String kindPrefix,
                                      java.util.function.Function<TechnicalServices.Binding, String> hookFactory) {
        var bindings = service.getTechnicalBindings();
        if (bindings.isEmpty()) return "";
        var names = new ArrayList<String>();
        var fields = new StringBuilder();
        // A continuation captures the wired repository, so each application needs its own instance.
        boolean proceed = TechnicalServices.canProceed(service);
        String modifier = proceed ? "    private final " : "    private static final ";
        for (var binding : bindings) {
            if (names.contains(binding.name())) continue;
            names.add(binding.name());
            fields.append(modifier).append("com.servpp.service.technical.TechnicalService $sppTechnical_").append(names.size() - 1)
                    .append(" = ").append(hookFactory.apply(binding)).append(";\n");
        }
        if (proceed) {
            fields.append("""
                        public void awaitProceed() {
                            if ($sppTechnical_0 instanceof com.servpp.service.technical.ProceedingService hook) hook.awaitIdle();
                        }
                        public void closeProceed() {
                            if ($sppTechnical_0 instanceof com.servpp.service.technical.ProceedingService hook) hook.close();
                        }
                    """);
        }
        boolean quantum = TechnicalServices.quantumBoundary(service);
        boolean query = "ATOMIC_QUERY".equals(service.getGeneratedServiceKindLiteral())
                && (service.hasRepositoryHydrationRules() || service.scopeItem != null && service.scopeItem.hasQueryBindings());
        var before = new StringBuilder();
        var after = new StringBuilder();
        var failure = new StringBuilder();
        var selectors = new ArrayList<String>();
        for (var binding : bindings) {
            String hook = "$sppTechnical_" + names.indexOf(binding.name());
            boolean first = binding.phase().equals("before");
            String selector = "$select_" + names.indexOf(binding.name());
            String previous = selectors.isEmpty() ? "false" : String.join(" || ", selectors);
            String check = "com.servpp.service.technical.TechnicalFrame.validate(" + hook + ", " + quantum + ", "
                    + (query && first) + ", " + previous + ");";
            if (first) {
                fields.append(modifier).append("boolean ").append(selector).append(" = ").append(check).append("\n");
                selectors.add(selector);
                if (proceed) {
                    for (var number : service.getScopeItem().getBusinessNumbers())
                        before.append("                    if (" + hook + " instanceof com.servpp.service.technical.ProceedingService) "
                                + "com.servpp.service.runtime.BusinessNumbering.assign(arguments[0], "
                                + TechnicalServices.quote(number.target().getObjectIdPath()) + ", "
                                + TechnicalServices.quote(number.prefix()) + ");\n");
                }
                String invoke = hook + ".handle(frame.before(" + selector + "));";
                before.append("                    ").append(quantum
                        ? "try { " + invoke + " } catch (RuntimeException | Error e) { frame.afterFailed(false, e); }"
                        : invoke).append("\n");
            } else {
                fields.append("    static { ").append(check).append(" }\n");
                if (binding.phase().equals("after"))
                    after.append("                    try { ").append(hook).append(".handle(after); } catch (RuntimeException | Error e) { frame.afterFailed(")
                            .append(hook).append(".critical(), e); }\n");
                else
                    failure.append("                    try { ").append(hook).append(".handle(failed); } catch (RuntimeException | Error e) { if (e != original) original.addSuppressed(e); }\n");
            }
        }
        return fields + """
                    private Object $sppIntercept(Object[] arguments, java.util.function.Function<com.servpp.service.technical.ReadSource, Object> body) {
                        try (var evidence = com.servpp.service.transaction.ScenarioCommitEvidence.begin();
                             var frame = new com.servpp.service.technical.TechnicalFrame(%s, %s, arguments, evidence, %s)) {
                            return com.servpp.service.technical.UpdateFieldPlans.invoke(() -> {
                                try {
                %s                    Object result = %s;
                %s                    return result;
                                } catch (RuntimeException | Error original) {
                %s                    throw original;
                                }
                            });
                        }
                    }
                """.formatted(serviceName, kindPrefix + service.getGeneratedServiceKindLiteral(), quantum, before,
                (quantum ? "" : "frame.replayed() ? frame.replay() : ") + "body.apply(frame.enterBody())",
                after.isEmpty() ? "" : "ATOMIC_QUERY".equals(service.getGeneratedServiceKindLiteral())
                        ? "                    if (frame.reportAfter()) {\n"
                                + "                        var after = frame.after(result);\n"
                                + after.toString().indent(4) + "                    }\n"
                        : "                    var after = frame.after(result);\n" + after,
                failure.isEmpty() ? "" : "                    var failed = frame.failure(original);\n" + failure);
    }

    public static String configuredHook(TechnicalServices.Binding binding) {
        String config = binding.implementation().configuration().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                .map(entry -> "java.util.Map.entry(" + TechnicalServices.quote(entry.getKey()) + ", " + AppWiringEmit.physicalValue(entry.getValue()) + ")")
                .collect(Collectors.joining(", "));
        return "com.servpp.service.technical.TechnicalFrame.configured(new " + binding.implementation().className()
                + "(), java.util.Map.ofEntries(" + config + "))";
    }

    /** execute enters once and calls the private implementation, just like the typed entry. */
    public static String executeCall(SppService service) {
        if (service.getTechnicalBindings().isEmpty() || TechnicalServices.canProceed(service)) return service.getFuncName() + "(";
        if (service instanceof SppScenario) return "$sppScenarioBody(";
        return "$sppInvoke($sppSource" + (service.getParameterNamesJava().isEmpty() ? "" : ", ");
    }

    public static String scenarioOpen(SppService service) {
        return service.getTechnicalBindings().isEmpty() ? "{" : "$sppIntercept(params, $sppSource -> {";
    }
    public static String scenarioClose(SppService service) { return service.getTechnicalBindings().isEmpty() ? "" : ")"; }

    /** Atomic entry: closes a generated wrapper that runs the frame and opens the private method holding the body. */
    public static String atomicBodyEntry(SppService service) {
        String names = service.getParameterNamesJava(), func = service.getFuncName();
        String signature = service.getParameterSignatureJava();
        boolean writes = service.hasLocalTxBody();
        // A writing (or quantum) service's body runs on the caller's LocalTx: $body(tx, ...); the interface method joins
        // the open one (a quantum update that writes no repository runs on a detached boundary holding its restores).
        String open = service.hasPersistenceRules() ? "com.servpp.service.repository.RepositoryWrites.joined(this.$sppRepositorySupplier, "
                : "com.servpp.service.ngr.LocalTx.detached(";
        String call = writes ? open + "$sppTx -> $body($sppTx" + (names.isBlank() ? "" : ", " + names) + "))" : "$sppBody_" + func + "(" + names + ")";
        String body = writes ? writingBodyMembers(service) + "    public void $body(com.servpp.service.ngr.LocalTx $sppTx" + (signature.isBlank() ? "" : ", " + signature) + ") {\n"
                + (names.isBlank() || service.hostedPushBody() ? "" : "        $sppTx.onRollback(com.servpp.service.ngr.ArgumentRestore.capture(" + names + "));\n")
                : "    private void $sppBody_" + func + "(" + signature + ") {\n";
        if (writes && service.hasObjectSnapshotRules() && (service.hasPersistenceRules() || !service.localTxDelegate()))
            body = snapshotBody(service, body);
        if (service.hasPersistenceRules() || !service.localTxDelegate() && !service.memoryUpdate()) { /* writing / quantum update: above */ }
        else {
            // A delegate called through its interface (outside a LocalTx block) keeps the old provider path (no tx) and
            // its default argument participant; on a LocalTx its restore goes on the tx. So does an update that writes
            // nothing (no restore is taken outside a transaction block).
            call = "$body(null" + (names.isBlank() ? "" : ", " + names) + ")";
            body = "    public void $body(com.servpp.service.ngr.LocalTx $sppTx" + (signature.isBlank() ? "" : ", " + signature) + ") {\n"
                    + (names.isBlank() ? "" : "        if ($sppTx != null) $sppTx.onRollback(com.servpp.service.ngr.ArgumentRestore.capture(" + names + "));\n");
        }
        if (service.getTechnicalBindings().isEmpty()) {
            if (!writes && !"ATOMIC_UPDATE".equals(service.getGeneratedServiceKindLiteral())) return "";
            return "        com.servpp.service.technical.UpdateFieldPlans.invoke(() -> { " + call + "; return null; });\n    }\n\n" + body;
        }
        String args = names.isBlank() ? "" : ", " + names;
        String params = signature.isBlank() ? "" : ", " + signature;
        if (writes) {
            // LocalTx and delegate providers enter through $body, keeping their caller's undo/quantum boundary.
            call = call.replace("$body(", "$sppWrite(");
            body = "    public void $body(com.servpp.service.ngr.LocalTx $sppTx" + params + ") {\n"
                    + (TechnicalServices.canProceed(service) ? "        com.servpp.service.runtime.GeneratedServiceEntry.requireAtomicCaller();\n" : "")
                    + "        $sppIntercept(new Object[]{" + names + "}, $sppSource -> { $sppWrite($sppTx" + args + "); return null; });\n    }\n\n"
                    + body.replace("public void $body(", "private void $sppWrite(");
        } else {
            call = "$sppBody_" + func + "($sppSource" + args + ")";
            body = "    private void $sppBody_" + func + "(com.servpp.service.technical.ReadSource $sppSource" + params + ") {\n";
        }
        return "        com.servpp.service.runtime.GeneratedServiceEntry.requireAtomicCaller();\n"
                + "        $sppIntercept(new Object[]{" + names + "}, $sppSource -> { $sppInvoke($sppSource" + args + "); return null; });\n    }\n\n"
                + "    private void $sppInvoke(com.servpp.service.technical.ReadSource $sppSource" + params + ") {\n"
                + "        " + call + ";\n    }\n\n" + body;
    }
    /**
     * The APP scope snapshot rules of a LocalTx-bodied update, written by its $body (NGR; formerly a participant
     * decoration that converted LocalTx blocks never ran): BEFORE rules ahead of the business body, AFTER rules after
     * it, COMMIT rules just before the transaction commits; AFTER_COMMIT rules at both points, as before. The business
     * body moves to {@code $sppSnapshotBody}.
     */
    private static String snapshotBody(SppService service, String body) {
        String names = service.getParameterNamesJava(), signature = service.getParameterSignatureJava();
        List<String> parameters = names.isBlank() ? List.of() : java.util.Arrays.stream(names.split(",")).map(String::trim).toList();
        var before = new StringBuilder(); var after = new StringBuilder(); var commit = new StringBuilder();
        for (var rule : service.getScopeItem().getObjectSnapshotRules()) {
            String write = snapshotWrite(rule, parameters);
            switch (rule.timing()) {
                case before -> before.append("        ").append(write.replace("$PHASE", "BEFORE")).append("\n");
                case after -> after.append("        ").append(write.replace("$PHASE", "AFTER")).append("\n");
                case commit -> commit.append("            ").append(write.replace("$PHASE", "COMMIT")).append("\n");
                case afterCommit -> {
                    after.append("        ").append(write.replace("$PHASE", "AFTER")).append("\n");
                    commit.append("            ").append(write.replace("$PHASE", "COMMIT")).append("\n");
                }
            }
        }
        var java = new StringBuilder(body);
        java.append("        if (this.$sppSnapshots == null) throw new IllegalStateException(\"SNAPSHOT_WRITES_NOT_CONFIGURED: \" + getName());\n");
        java.append("        final com.servpp.service.repository.ObjectRepository $sppSnapshotRepository = this.$sppSnapshots.on($sppTx);\n");
        java.append("        final Object[] $sppSnapshotArguments = new Object[]{").append(names).append("};\n");
        java.append(before);
        java.append("        $sppSnapshotBody($sppTx").append(names.isBlank() ? "" : ", " + names).append(");\n");
        java.append(after);
        if (!commit.isEmpty()) java.append("        $sppTx.beforeCommit(() -> {\n").append(commit).append("        });\n");
        java.append("    }\n\n    private void $sppSnapshotBody(com.servpp.service.ngr.LocalTx $sppTx").append(signature.isBlank() ? "" : ", " + signature).append(") {\n");
        return java.toString();
    }

    private static String snapshotWrite(com.servpp.lang.models.app.ObjectSnapshotRule rule, List<String> parameters) {
        String paths = rule.objectIdPaths().stream().map(path -> "\"" + SppSourcePosition.escapeJava(path) + "\"").collect(Collectors.joining(", "));
        return switch (rule.source()) {
            case argument -> "this.$sppSnapshots.argument($sppSnapshotRepository, \"" + rule.getObjectType() + "\", "
                    + parameters.get(rule.argumentIndex()) + ", $sppSnapshotArguments, " + paths + ");";
            case current -> "this.$sppSnapshots.current($sppSnapshotRepository, \"" + rule.getObjectType() + "\", \""
                    + SppSourcePosition.escapeJava(rule.objectIdPaths().get(0)) + "\", $sppSnapshotArguments, " + paths + ");";
            case transaction -> "this.$sppSnapshots.transaction($sppSnapshotRepository, $sppTx, \"$PHASE\");";
        };
    }

    /** Members of a LocalTx-bodied update with snapshot rules: the resolvers the runtime hands it at install. */
    public static String snapshotMembers(SppService service) {
        if (!service.hasLocalTxBody() || !service.hasObjectSnapshotRules()
                || !service.hasPersistenceRules() && service.localTxDelegate()) return "";
        return "    private com.servpp.service.repository.SnapshotWrites $sppSnapshots;\n"
                + "    @Override public void configureSnapshotWrites(com.servpp.service.repository.SnapshotWrites writes) { this.$sppSnapshots = writes; }\n\n";
    }

    /**
     * A writing update restores its arguments through the restore its $body registers on the LocalTx (passed up to the
     * owning transaction), so a scenario block must not snapshot them again: its participant is a no-op (a graph update
     * already declares one).
     */
    private static String writingBodyMembers(SppService service) {
        if (QuantumEmit.straight(service) && QuantumEmit.graph(service)) return snapshotMembers(service);
        return snapshotMembers(service) + "    @Override public com.servpp.service.transaction.TransactionParticipant getTransactionParticipant() {\n"
                + "        return com.servpp.service.transaction.TransactionParticipant.noop(getTransactionResourceId());\n    }\n\n";
    }

    public static String atomicExecuteEntry(SppService service) {
        if (service.getTechnicalBindings().isEmpty() || TechnicalServices.canProceed(service)) return "";
        return "        com.servpp.service.runtime.GeneratedServiceEntry.requireAtomicCaller();\n"
                + "        return $sppIntercept(params, $sppSource -> $sppExecute($sppSource, params));\n    }\n\n"
                + "    private Object $sppExecute(com.servpp.service.technical.ReadSource $sppSource, Object... params) {\n";
    }
}
