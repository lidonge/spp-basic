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
 * NGR seam (docs/ngr/extension-points.md). S3: repository/persistence/snapshot emission (typed DAO calls, hydration, copy/restore).
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class RepoEmit {
    private RepoEmit() { }

    public static String getObjectSnapshotImports(SppService self) {
        if (!self.hasObjectSnapshotRules() && !self.hasRepositoryHydrationRules()) {
            return "";
        }
        StringBuilder imports = new StringBuilder();
        imports.append("import java.util.List;\n");
        if (self.hasObjectSnapshotRules()) {
            imports.append("import com.servpp.service.repository.ObjectSnapshotRule;\n").append("import com.servpp.service.repository.ObjectSnapshotRuleProvider;\n");
        }
        if (self.hasRepositoryHydrationRules()) {
            imports.append("import com.servpp.service.repository.RepositoryHydrationRuleProvider;\n").append("import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule;\n");
        }
        return imports.toString();
    }

    public static String getObjectSnapshotInterface(SppService self) {
        StringBuilder interfaces = new StringBuilder();
        if (self.scopeItem != null && self.scopeItem.hasQueryBindings()) {
            interfaces.append(", com.servpp.service.query.QueryBindingProvider");
        }
        if (self.hasObjectSnapshotRules()) {
            interfaces.append(", ObjectSnapshotRuleProvider");
            // Snapshot rules are written by the generated $body (NGR); no runtime participant decoration exists.
            if (InterceptEmit.snapshotMembers(self).isEmpty())
                throw new IllegalStateException("SPP_SNAPSHOT_RULES_NEED_LOCALTX_BODY: APP snapshot rules of " + self.getDomainName() + "."
                        + self.getFuncName() + " need a writing update with a generated LocalTx body");
            interfaces.append(", com.servpp.service.repository.SnapshotWrites.Aware");
        }
        if (self.hasRepositoryHydrationRules()) {
            interfaces.append(", RepositoryHydrationRuleProvider, com.servpp.service.repository.RepositoryReadsAware");
        }
        return interfaces.toString();
    }

    /** The install-time wiring of the service's APP rules (NGR): exactly the resources it uses, no runtime decoration. */
    public static String wiringInterface(SppService self) {
        return wiringLines(self).isEmpty() ? "" : ", com.servpp.service.repository.GeneratedWiring"
                + (com.servpp.lang.models.app.TechnicalServices.canProceed(self)
                ? ", com.servpp.service.technical.ProceedingService.Host" : "");
    }

    public static String wiringMethod(SppService self) {
        String lines = wiringLines(self);
        return lines.isEmpty() ? "" : "    @Override public void sppWire(com.servpp.service.repository.ServiceWiring wiring) {\n" + lines + "    }\n\n";
    }

    private static String wiringLines(SppService self) {
        var j = new StringBuilder();
        if (self.hasPersistenceRules()) j.append("        configureRepositoryWrites(wiring.repository());\n");
        if (com.servpp.lang.models.app.TechnicalServices.canProceed(self)) {
            var type = self.getServiceBody().getSppLocalVarList().getFirst().getServiceJavaType();
            j.append("        if ($sppTechnical_0 instanceof com.servpp.service.technical.ProceedingService hook)\n")
                    .append("            hook.bindBatch(getName(), ").append(type).append(".class, values -> ")
                    .append("com.servpp.service.runtime.GeneratedServiceEntry.proceed(this, values, tx -> ")
                    .append("com.servpp.service.repository.JdbcInsertBatch.run(() -> values.forEach(value -> $sppWrite(tx, value)))));\n");
        }
        if (self.hasRepositoryHydrationRules()) j.append("        configureRepositoryReads(wiring.reads());\n");
        if (self.scopeItem != null && self.scopeItem.hasQueryBindings()) j.append("        configureQueryRepository(wiring.repository());\n");
        if (self.hasObjectSnapshotRules()) j.append("        configureSnapshotWrites(wiring.snapshots(getTransactionResourceId()));\n");
        return j.toString();
    }

    public static String getPersistenceInterface(SppService self) {
        if (!self.hasPersistenceRules()) return "";
        return ", com.servpp.service.repository.RepositoryWriteRuleProvider"
                + (RepoWriteEmit.hasSeeds(self) ? ", com.servpp.service.repository.RepositoryWrites.SeedProvider" : "");
    }

    /** The repository binding, footprint and spptest seeds of a generated update (typed writes, {@link RepoWriteEmit}). */
    public static String getPersistenceRuleMethods(SppService self) {
        return self.hasPersistenceRules() ? RepoWriteEmit.members(self) : "";
    }

    public static String getBusinessNumberAssignmentStatement(SppService self) {
        if (self.scopeItem == null)
            return "";
        return java.util.stream.Stream.concat(self.scopeItem.getBusinessNumbers().stream().map(number -> "        com.servpp.service.runtime.BusinessNumbering.assign(" + self.serviceBody.getLocalVar(number.target().argumentIndex()).getName() + ", \"" + number.target().getObjectIdPath() + "\", \"" + number.prefix() + "\");"), self.scopeItem.getRecordValues().stream().map(value -> "        " + com.servpp.lang.models.app.TechnicalServices.javaRecordInsert(self.serviceBody.getLocalVar(value.target().argumentIndex()).getName(), value))).collect(Collectors.joining("\n"));
    }

    public static String getPersistencePreparationStatement(SppService self) {
        return self.hasPersistenceRules() ? RepoWriteEmit.preparation(self) : "";
    }

    /** The typed writes of the APP persistence rules; owned performer rows before them (after them for a delete). */
    public static String getPersistenceCompletionStatement(SppService self) {
        if (!self.hasPersistenceRules())
            return "";
        String writes = RepoWriteEmit.completion(self);
        String owned = RepoWriteEmit.ownedRoleWrites(self);
        return "delete".equals(self.persistenceOperation) ? writes + owned : owned + writes;
    }

    public static String getDefaultPersistenceStatement(SppService self) {
        if (self.getDefaultPersistenceClass() == null || RepoEmit.returnsDefaultQueryResult(self)) {
            return "";
        }
        String arguments = self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(","));
        return "        mapper" + self.defaultClass.getName() + "." + self.funcName + "(" + arguments + ");";
    }

    /**
     * A generated Get/Search service is void like every participant service, so its mapper result
     * belongs to the response object that {@code execute} creates, not to the void method.
     */
    public static String getDefaultQueryResponseStatement(SppService self) {
        if (self.getDefaultPersistenceClass() == null || !RepoEmit.returnsDefaultQueryResult(self)) {
            return "";
        }
        String arguments = self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getRequestArgumentCall).collect(Collectors.joining(","));
        SppLocalVar returnValue = self.returns.getSppLocalVarList().get(0);
        return "        ret.set" + NameUtil.firstToLowerCase(returnValue.getParticipantWireName(), false) + "(  mapper" + self.defaultClass.getName() + "." + self.funcName + "(" + arguments + ") );";
    }

    public static boolean returnsDefaultQueryResult(SppService self) {
        return self.serviceType == IConstance.ServiceType.query && !self.returns.getSppLocalVarList().isEmpty();
    }

    /**
     * The APP query bindings of the service (NGR): one bound executor per binding, created when the service is built,
     * and the repository the generated wiring hands over. {@link #queryBindingStatement} fills the results.
     */
    public static String queryBindingsMethod(SppService self) {
        if (self.scopeItem == null || !self.scopeItem.hasQueryBindings())
            return "";
        var method = new StringBuilder();
        var rules = self.scopeItem.getQueryBindings();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            method.append("    private final com.servpp.service.query.BoundQuery $sppQuery").append(i)
                    .append(" = new com.servpp.service.query.BoundQuery(new com.servpp.service.query.QueryBinding(\"").append(self.getFuncName()).append("\", \"").append(RoleEmit.escapeJava(self, rule.provider())).append("\", \"").append(RoleEmit.escapeJava(self, rule.reference())).append("\", ").append(rule.argumentIndex()).append(", \"").append(RoleEmit.escapeJava(self, rule.member())).append("\"));\n");
        }
        method.append("    private java.util.function.Supplier<com.servpp.service.repository.ObjectRepository> $sppQueryRepository;\n");
        method.append("    @Override public void configureQueryRepository(java.util.function.Supplier<com.servpp.service.repository.ObjectRepository> repository) { this.$sppQueryRepository = repository; }\n\n");
        return method.toString();
    }

    /** Fills the bound query results before the (empty) body runs, where the repository reads would fill them. */
    public static String queryBindingStatement(SppService self) {
        if (self.scopeItem == null || !self.scopeItem.hasQueryBindings())
            return "";
        var j = new StringBuilder("\n        var $sppQueryParameters = com.servpp.service.query.BoundQuery.parameters(getServiceParameterNames(), new Object[]{ ")
                .append(self.getParameterNamesJava()).append(" });\n");
        var rules = self.scopeItem.getQueryBindings();
        var parameters = self.serviceBody.getSppLocalVarList();
        boolean intercepted = !self.getTechnicalBindings().isEmpty();
        if (intercepted) j.append("        try (var $lease = com.servpp.service.technical.ReadSource.open($sppSource, $sppQueryRepository)) {\n");
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            j.append("        $sppQuery").append(i).append(".fill(")
                    .append(intercepted ? "$lease.repository()" : "$sppQueryRepository").append(", $sppQueryParameters, ")
                    .append(parameters.get(rule.argumentIndex()).getName()).append(", ")
                    .append(rule.collection()).append(", ").append(modelType(rule.rowClass())).append(".class);").append(i < rules.size() - 1 ? "\n" : "");
            j.append(QuantumEmit.queryBalances(self, rule, parameters.get(rule.argumentIndex()).getName()));
        }
        if (intercepted) j.append("\n        }");
        return j.toString();
    }

    public static String getObjectSnapshotRulesMethod(SppService self) {
        if (!self.hasObjectSnapshotRules() && !self.hasRepositoryHydrationRules()) {
            return RepoEmit.queryBindingsMethod(self);
        }
        StringBuilder method = new StringBuilder(RepoEmit.queryBindingsMethod(self));
        if (self.hasObjectSnapshotRules()) {
            method.append("    @Override\n");
            method.append("    public List<ObjectSnapshotRule> getObjectSnapshotRules() {\n");
            method.append("        return List.of(\n");
            List<com.servpp.lang.models.app.ObjectSnapshotRule> rules = self.scopeItem.getObjectSnapshotRules();
            for (int i = 0; i < rules.size(); i++) {
                com.servpp.lang.models.app.ObjectSnapshotRule rule = rules.get(i);
                method.append("                ObjectSnapshotRule.");
                if (rule.source() == com.servpp.lang.models.app.ObjectSnapshotRule.Source.argument) {
                    method.append(rule.appDdlInferred() ? "appDdlArgument(" : "argument(").append(rule.argumentIndex()).append(", \"").append(rule.getObjectType()).append("\", ");
                    RepoEmit.appendObjectSnapshotIdPaths(self, method, rule);
                    RepoEmit.appendObjectSnapshotTimingAndRepository(self, method, rule);
                    method.append(")");
                } else if (rule.source() == com.servpp.lang.models.app.ObjectSnapshotRule.Source.current) {
                    method.append("current(\"").append(rule.getObjectType()).append("\", ");
                    RepoEmit.appendObjectSnapshotIdPaths(self, method, rule);
                    RepoEmit.appendObjectSnapshotTimingAndRepository(self, method, rule);
                    method.append(")");
                } else {
                    method.append("transaction(");
                    if (rule.repositoryName() != null) {
                        method.append("ObjectSnapshotRule.Timing.").append(RepoEmit.objectSnapshotRuntimeTimingName(self, rule.timing())).append(", \"").append(rule.repositoryName()).append("\"");
                    } else if (rule.timing() != com.servpp.lang.models.app.ObjectSnapshotRule.Timing.afterCommit) {
                        method.append("ObjectSnapshotRule.Timing.").append(RepoEmit.objectSnapshotRuntimeTimingName(self, rule.timing()));
                    }
                    method.append(")");
                }
                if (i < rules.size() - 1) {
                    method.append(",");
                }
                method.append("\n");
            }
            method.append("        );\n");
            method.append("    }\n\n");
        }
        if (self.hasRepositoryHydrationRules()) {
            method.append(repositoryReadMembers(self));
            method.append("    @Override\n");
            method.append("    public List<HydrationRule> getRepositoryHydrationRules() {\n        return $SPP_HYDRATION_RULES;\n    }\n\n");
            method.append("    private static final List<HydrationRule> $SPP_HYDRATION_RULES = List.of(\n");
            List<com.servpp.lang.models.app.RepositoryHydrationRule> rules = self.scopeItem.getRepositoryHydrationRules();
            for (int i = 0; i < rules.size(); i++) {
                com.servpp.lang.models.app.RepositoryHydrationRule rule = rules.get(i);
                method.append("                ");
                RepoEmit.appendRepositoryHydrationRule(self, method, rule);
                RepoEmit.appendRepositoryKeyRewrites(self, method, rule);
                var projection = self.repositoryResultProjections.get(rule.responseMethodName());
                if (projection != null) {
                    var player = projection.source();
                    String owner = repositoryResultOwner(self, player);
                    method.append(".projectResult(").append(self.getBasePackage()).append(".").append(owner)
                            .append(".model.").append(player.getName()).append(".class, ").append(projection.javaFields()).append(")");
                }
                if (self.scopeItem.isOptionalRepository()) {
                    method.append(".asOptional()");
                }
                var readTarget = self.serviceBody.getQualifieField(rule.responseMethodName());
                if (readTarget != null)
                    method.append(".transactionRead(").append(!TxEmit.hasQuantumFields(readTarget.getType())).append(")");
                if (self.scopeItem.isRepositoryReadLocked()) {
                    method.append(".forUpdate()");
                }
                if (i < rules.size() - 1) {
                    method.append(",");
                }
                method.append("\n");
            }
            method.append("        );\n\n");
            method.append(repositoryReadPlans(self));
        }
        return method.toString();
    }

    // ----- NGR S3: emitted repository reads (the hydration the generic proxy used to run around the service)

    /** The reads of the service body: field, configuration and the repository the direct scenario path reads. */
    static String repositoryReadMembers(SppService self) {
        return "    private com.servpp.service.repository.RepositoryReads $sppReads;\n"
                + "    @Override public void configureRepositoryReads(com.servpp.service.repository.RepositoryReads reads) { this.$sppReads = reads; }\n"
                + "    @Override public com.servpp.service.repository.RepositoryReads repositoryReads() { return $sppReads; }\n\n";
    }

    /** The first statement of the service body: the participant reads of the S++ scope, in declaration order. */
    public static String repositoryReadStatement(SppService self) {
        if (!self.hasRepositoryHydrationRules()) return "";
        String arguments = self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", "));
        return "        if ($sppReads == null) throw new IllegalStateException(\"PERSISTENCE_REPOSITORY_REQUIRED\");\n"
                + "        $sppReads.hydrate(" + (self.getTechnicalBindings().isEmpty() || self.getServiceType() != IConstance.ServiceType.query
                        ? "" : "$sppSource, ") + "$SPP_READS, new Object[]{" + arguments + "});" + memberReads(self, null);
    }

    static String memberReads(SppService self, SppLocalVar playedRole) {
        var code = new StringBuilder();
        String qualifier = playedRole == null ? "" : "java.util.";
        for (var arg : self.serviceBody.getSppLocalVarList()) {
            if (playedRole != null && arg != playedRole) continue;
            if (arg.getArrayDimension() != 0 || !(arg.getType() instanceof SppClass owner)) continue;
            for (var field : owner.getSppFieldList()) {
                var layout = field.memberStorage();
                if (layout == null) continue;
                var member = layout.element();
                // A member table with APP concurrency: snapshot reads its revisions from the snapshot store of the repository
                // that serves the read (explicit per-table key); the default version-column table passes nothing.
                boolean snapshot = snapshotMember(self, member);
                if (snapshot && !self.hasRepositoryHydrationRules())
                    throw new IllegalStateException("SPP_SNAPSHOT_MEMBER_NEEDS_REPOSITORY_READS: " + self.getDomainName() + "." + self.getName()
                            + " reads the stored members of " + member.getName() + " (APP concurrency: snapshot) without a repository read of its own");
                String key = memberOwnerKey(self, arg.getName(), layout);
                code.append("\n        if (").append(key).append(" != null) ")
                        .append(NameUtil.getNameCall(arg.getName() + "." + field.getName(), true))
                        .append('(').append(memberView(self, field, key, qualifier, snapshot ? "$sppReads.repository()" : null)).append(");");
            }
        }
        return code.toString();
    }

    /**
     * The key the members of {@code layout} are stored under, for the owner {@code owner}, as one expression: the owner key
     * fact; for an owner key that is a foreign key, the referenced key fact, or the composite object id of its facts in key
     * order ({@link MemberStorage#ownerKeyFacts}). Null when the referenced participant or a key part is missing: the owner
     * then gets no member view (no members), as an owner without its key.
     */
    static String memberOwnerKey(SppService self, String owner, MemberStorage layout) {
        var facts = layout.ownerKeyFacts(self.declaringDomain);
        if (facts.size() == 1 && facts.getFirst().equals(layout.ownerKey())) return NameUtil.getNameCall(owner + "." + layout.ownerKey());
        String reference = NameUtil.getNameCall(owner + "." + layout.ownerKey());
        var parts = facts.stream().map(fact -> NameUtil.getNameCall(owner + "." + fact)).toList();
        if (parts.size() == 1) return "(" + reference + " == null ? null : " + parts.getFirst() + ")";
        return "(" + reference + " == null || " + parts.stream().map(part -> "java.util.Objects.isNull(" + part + ")")
                .collect(java.util.stream.Collectors.joining(" || ")) + " ? null : com.servpp.service.repository.CompositeObjectId.encode(java.util.List.of("
                + String.join(", ", parts) + ")))";
    }

    /** True when the member table of {@code member} has APP {@code concurrency: snapshot} (no version column). */
    static boolean snapshotMember(SppService self, SppClass member) {
        return self.declaringDomain.getRuleBlock().getAllTables().values().stream()
                .anyMatch(t -> t.getEntity() != null && t.getEntity().getName().equals(member.getName()) && !t.isVersioned());
    }

    /**
     * The member view of one stored collection of the owner whose key is {@code key}: {@code new JdbcMembers<>(...)}.
     * {@code snapshotRepository} is the repository expression whose snapshot store holds the revisions of a
     * {@code concurrency: snapshot} member table, or null for a version-column member table.
     */
    static String memberView(SppService self, SppField field, String key, String qualifier, String snapshotRepository) {
        var code = new StringBuilder();
        var layout = field.memberStorage();
        var member = layout.element();
        var attributes = member.getSppFieldList().stream().filter(SppField::isQuantum).toList();
        var links = java.util.stream.Stream.concat(self.declaringDomain.getRuleBlock().getAllTables().values().stream()
                .flatMap(table -> table.getEntity().getSppFieldList().stream()).map(SppField::memberStorage),
                        MemberStorage.played(self.declaringDomain).stream())
                .filter(other -> other != null && other.element() == member).map(MemberStorage::links).toList();
        String table = self.getBasePackage() + "." + self.getDomainName() + ".repo." + tableClassName(member.getName());
        code.append("new com.servpp.service.repository.JdbcMembers<").append(member.getPackageName()).append('.')
                .append(member.getName()).append(">(new ").append(table).append("(), \"").append(layout.links())
                .append("\", ").append(key).append(", $m -> ").append(NameUtil.getNameCall("$m." + layout.key()))
                .append(", $m -> ").append(NameUtil.getNameCall("$m." + layout.order())).append(", ")
                .append(qualifier).append(QuantumEmit.javaStringList(attributes.stream().map(a -> member.getName() + "." + a.getName()).toList()))
                .append(", ($m, $q) -> { ");
        for (var attribute : attributes) {
            String value = "$q.getOrDefault(\"" + member.getName() + "." + attribute.getName() + "\", java.math.BigDecimal.ZERO)";
            code.append(NameUtil.getNameCall("$m." + attribute.getName(), true)).append('(')
                    .append(QuantumEmit.fromDecimal(QuantumEmit.decimalType(attribute.getJavaType()), value)).append("); ");
        }
        code.append(RoleEmit.bindLoadedMember(self, member));
        var binding = self.declaringDomain.boundCollection(field);
        code.append("}, ").append(qualifier).append(QuantumEmit.javaStringList(links)).append(", ")
                .append(binding == null ? "null" : "\"" + RoleEmit.escapeJava(self, binding.descriptor()) + "\"")
                .append(", ").append(field.isArrayUnique())
                .append(snapshotRepository == null ? "" : ", " + snapshotRepository).append(")");
        return code.toString();
    }

    static String repositoryReadPlans(SppService self) {
        var rules = self.scopeItem.getRepositoryHydrationRules();
        var j = new StringBuilder();
        for (int i = 0; i < rules.size(); i++) if (rules.get(i).queryForm()) j.append(queryBinder(self, rules.get(i), i));
        j.append("    private static final List<com.servpp.service.repository.RepositoryReads.Plan> $SPP_READS = List.of(\n");
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            String[] target = repositoryParticipantTarget(self, rule).substring("@participant:".length()).split(":", 2);
            int root = Integer.parseInt(target[0]);
            var parameters = self.serviceBody.getSppLocalVarList();
            var readers = new java.util.StringJoiner(", ", "java.util.Arrays.asList(", ")");
            for (var key : rule.keyTargets()) readers.add("(java.util.function.Function<Object, Object>) " + keyReader(self, rule, key));
            var rootParameter = parameters.get(root);
            String element = rootParameter.getArrayDimension() > 0 && rootParameter.getType() instanceof SppClass cls ? modelType(cls) + ".class" : "null";
            String member = target.length < 2 || target[1].isEmpty() ? "null" : memberAccess(self, rootParameter, target[1]);
            j.append("            new com.servpp.service.repository.RepositoryReads.Plan($SPP_HYDRATION_RULES.get(").append(i).append("), ")
                    .append(readers).append(", ").append(element).append(", ").append(member);
            if (rule.queryForm()) j.append(", ").append(queryConstant(self, i)).append(", args -> $bind").append(i).append("(args)");
            j.append(")").append(i < rules.size() - 1 ? ",\n" : "\n");
        }
        return j.append("    );\n\n").toString();
    }

    /** A provider emitted later has no generated package on its model yet. */
    public static String repositoryResultOwner(SppService service, SppClass player) {
        var project = service.getDeclaringDomain().getProject();
        return project == null ? service.getDomainName() : project.getSppDomainMap().values().stream()
                .filter(domain -> domain.getSppClass(player.getName()) == player)
                .map(SppDomain::getName).findFirst().orElse(service.getDomainName());
    }

    private static String modelType(SppClass cls) {
        return cls.getBasePackage() + "." + cls.getDomainName() + ".model." + cls.getName();
    }

    private static String accessor(SppField field) {
        return Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1);
    }

    /** The source class a key target reads from: the parameter's model (its element for a collection). */
    private static SppClass sourceClass(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget key) {
        var parameters = self.serviceBody.getSppLocalVarList();
        if (key.argumentIndex() >= 0 && key.argumentIndex() < parameters.size()
                && parameters.get(key.argumentIndex()).getType() instanceof SppClass cls && !cls.getSppFieldList().isEmpty()) return cls;
        if (self.declaringDomain != null && self.declaringDomain.getSppClass(key.getObjectType()) instanceof SppClass cls) return cls;
        return null;
    }

    /** The typed reader of one key target: a null-safe getter chain from the argument to the key value. */
    static String keyReader(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule rule,
                            com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget key) {
        String path = key.getObjectIdPath();
        if (key.isConstant() || path == null || path.equals("@value") || path.equals("@singleton") || path.equals("@storageIdentity")) return "null";
        SppClass current = sourceClass(self, key);
        if (current == null)
            throw new IllegalStateException("SPP_REPOSITORY_READ: no model for key " + path + " of " + self.getFuncName());
        var code = new StringBuilder("(a -> { Object v = (" + modelType(current) + ") a; ");
        String[] segments = path.split("\\.");
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            code.append("if (v == null) return null; ");
            if (segment.equals("@storageIdentity")) {
                if (i != segments.length - 1)
                    throw new IllegalStateException("SPP_REPOSITORY_READ: storage identity inside key path " + path + " of " + self.getFuncName());
                code.append("v = ((com.servpp.service.repository.StorageIdentified) v).sppStorageIdentity(); ");
                break;
            }
            SppField field = current == null ? null : current.getField(segment);
            if (field == null)
                throw new IllegalStateException("SPP_REPOSITORY_READ: key path " + path + " has no property " + segment + " (" + self.getFuncName() + ")");
            code.append("v = ((").append(modelType(current)).append(") v).get").append(accessor(field)).append("(); ");
            current = field.getType() instanceof SppClass next && !next.getSppFieldList().isEmpty() && field.getArrayDimension() == 0 ? next : null;
        }
        return code.append("return v; })").toString();
    }

    /** Typed access to a member target {@code a.b} of the root participant: the owner chain, the getter and the fluent writer. */
    static String memberAccess(SppService self, SppLocalVar root, String member) {
        if (!(root.getType() instanceof SppClass rootClass) || root.getArrayDimension() != 0)
            throw new IllegalStateException("SPP_REPOSITORY_READ: member target " + member + " needs a participant (" + self.getFuncName() + ")");
        String[] segments = member.split("\\.");
        SppClass owner = rootClass;
        var ownerCode = new StringBuilder("r -> { Object v = r; ");
        for (int i = 0; i < segments.length - 1; i++) {
            SppField field = owner.getField(segments[i]);
            if (field == null || !(field.getType() instanceof SppClass next) || field.getArrayDimension() != 0)
                throw new IllegalStateException("SPP_REPOSITORY_READ: member path " + member + " (" + self.getFuncName() + ")");
            ownerCode.append("if (v == null) return null; v = ((").append(modelType(owner)).append(") v).get").append(accessor(field)).append("(); ");
            owner = next;
        }
        ownerCode.append("return v; }");
        SppField property = owner.getField(segments[segments.length - 1]);
        if (property == null)
            throw new IllegalStateException("SPP_REPOSITORY_READ: member path " + member + " (" + self.getFuncName() + ")");
        String ownerType = modelType(owner);
        boolean collection = property.getArrayDimension() > 0;
        String element = property.getType() instanceof SppClass cls && !cls.getSppFieldList().isEmpty() ? modelType(cls) : null;
        String valueType = collection ? "java.util.List<" + element + ">" : element;
        if (valueType == null)
            throw new IllegalStateException("SPP_REPOSITORY_READ: member target " + member + " is not a participant (" + self.getFuncName() + ")");
        return "new com.servpp.service.repository.RepositoryReads.Member(" + ownerCode
                + ", o -> ((" + ownerType + ") o).get" + accessor(property) + "()"
                + ", (o, v) -> ((" + ownerType + ") o)." + property.getName() + "((" + valueType + ") v)"
                + ", " + collection + ", true, " + (collection ? element + ".class" : "null") + ", null)";
    }

    // ----- NGR S3: query rules. The SQL is a constant of the domain's generated queries class (RepositoryTableGenerator);
    // the binder below is the typed code that reads the call's arguments into the terms of that SQL.

    public static String queriesClassName(String domainName) {
        return domainName == null || domainName.isEmpty() ? "Queries" : Character.toUpperCase(domainName.charAt(0)) + domainName.substring(1) + "Queries";
    }

    public static String queryConstantName(int service, int rule) {
        return "Q" + service + "_" + rule;
    }

    /** The generated constant of query rule {@code rule} of {@code self}. */
    static String queryConstant(SppService self, int rule) {
        int service = self.declaringDomain.servicesWithRepositoryRules().indexOf(self);
        if (service < 0) throw new IllegalStateException("SPP_REPOSITORY_QUERY: service " + self.getFuncName() + " is not a service of its domain");
        return self.getBasePackage() + "." + self.getDomainName() + ".repo." + queriesClassName(self.getDomainName()) + "." + queryConstantName(service, rule);
    }

    private static String keyPathExpression(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule rule,
                                            com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget key, String source) {
        if ("@storageIdentity".equals(key.getObjectIdPath())) return "com.servpp.service.repository.QueryBinding.identity(" + source + ")";
        String reader = keyReader(self, rule, key);
        if (reader.equals("null"))
            return "((java.util.function.Function<Object, Object>) o -> { throw new IllegalStateException(\"REPOSITORY_KEY_READER_REQUIRED: " + key.getObjectIdPath() + "\"); }).apply(" + source + ")";
        return "((java.util.function.Function<Object, Object>) " + reader + ").apply(" + source + ")";
    }

    /** The static methods that bind the call's arguments to the terms of one query rule: null means the query is not run. */
    static String queryBinder(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule rule, int index) {
        var targets = rule.keyTargets();
        var j = new StringBuilder();
        String binding = "com.servpp.service.repository.QueryBinding";
        var blank = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) {
            var target = targets.get(i);
            String literal = queryBlankKey(self, target);
            blank[i] = literal == null ? "null" : "$q" + index + "b" + i;
            if (literal != null) j.append("    private static final com.servpp.service.repository.BlankKey ").append(blank[i]).append(" = ").append(literal).append(";\n");
        }
        for (int i = 0; i < targets.size(); i++) {
            var target = targets.get(i);
            if (target.op() == com.servpp.lang.models.app.RepositoryHydrationRule.Op.IN) continue;
            j.append("    private static Object $q").append(index).append("v").append(i).append("(Object[] args) {\n");
            if (target.isConstant()) j.append("        return ").append(target.constant()).append(";\n");
            else {
                j.append("        Object src = ").append(binding).append(".source(args, ").append(target.argumentIndex()).append(");\n");
                j.append("        if (src == null) return null;\n");
                String value = "@value".equals(target.getObjectIdPath()) ? "src" : keyPathExpression(self, rule, target, "src");
                j.append("        return ").append(binding).append(".value(").append(value).append(", ").append(blank[i]).append(", ")
                        .append(binding).append(".explicitBlank(src, \"").append(target.getObjectIdPath()).append("\"));\n");
            }
            j.append("    }\n");
        }
        j.append("    private static Object[] $bind").append(index).append("(Object[] args) {\n");
        var terms = new java.util.ArrayList<String>();
        var tuple = new java.util.ArrayList<String>();
        for (int i = 0; i < targets.size(); i++) {
            var target = targets.get(i);
            String name = "v" + i;
            if (target.op() == com.servpp.lang.models.app.RepositoryHydrationRule.Op.IN) {
                j.append("        Object s").append(i).append(" = ").append(binding).append(".source(args, ").append(target.argumentIndex()).append(");\n");
                String value = "@value".equals(target.getObjectIdPath()) ? "s" + i
                        : "s" + i + " == null ? null : " + keyPathExpression(self, rule, target, "s" + i);
                j.append("        java.util.List<Object> ").append(name).append(" = ").append(binding).append(".membership(").append(value).append(", ").append(blank[i]).append(");\n");
                j.append("        if (").append(name).append(".isEmpty()) return null;\n");
            } else {
                var rewrite = rule.keyRewrites().get(target.getRepositoryObjectIdPath());
                if (rewrite == null) {
                    j.append("        Object ").append(name).append(" = $q").append(index).append("v").append(i).append("(args);\n");
                    j.append("        if (").append(name).append(" == null) return null;\n");
                } else {
                    var text = new StringBuilder();
                    for (var term : rewrite) {
                        if (text.length() > 0) text.append(" + ");
                        if (term.literal()) text.append(repositoryKeyJavaLiteral(self, term.text()));
                        else {
                            int source = -1;
                            for (int k = 0; k < targets.size(); k++)
                                if (term.text().equals(targets.get(k).getRepositoryObjectIdPath())) source = k;
                            if (source < 0 || targets.get(source).op() == com.servpp.lang.models.app.RepositoryHydrationRule.Op.IN)
                                throw new IllegalStateException("SPP_REPOSITORY_QUERY: unknown repository key " + term.text() + " (" + self.getFuncName() + ")");
                            String part = "r" + i + "_" + source;
                            j.append("        Object ").append(part).append(" = $q").append(index).append("v").append(source).append("(args);\n");
                            j.append("        if (").append(part).append(" == null) return null;\n");
                            text.append("(String) ").append(part);
                        }
                    }
                    j.append("        String ").append(name).append(" = ").append(text.length() == 0 ? "\"\"" : text).append(";\n");
                    j.append("        if (").append(name).append(".isBlank()) return null;\n");
                }
                if (target.tuple()) { tuple.add(name); continue; }
            }
            terms.add(name);
        }
        terms.addAll(tuple);
        j.append("        return new Object[]{").append(String.join(", ", terms)).append("};\n    }\n\n");
        return j.toString();
    }

    public static String repositoryParticipantTarget(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule rule) {
        String[] path = rule.responseMethodName().split("\\.", 2);
        var parameters = self.serviceBody.getSppLocalVarList();
        for (int index = 0; index < parameters.size(); index++) if (parameters.get(index).getName().equals(path[0]))
            return "@participant:" + index + ":" + (path.length == 1 ? "" : path[1]);
        throw new IllegalStateException("Undefined query participant " + rule.responseMethodName());
    }

    public static void appendRepositoryKeyRewrites(SppService self, StringBuilder method, com.servpp.lang.models.app.RepositoryHydrationRule rule) {
        if (rule.keyRewrites().isEmpty())
            return;
        var entries = new java.util.StringJoiner(", ", ".interceptKeys(java.util.Map.ofEntries(", "))");
        for (var target : rule.keyTargets()) {
            String path = target.getRepositoryObjectIdPath();
            var expression = rule.keyRewrites().get(path);
            if (expression == null)
                continue;
            var terms = new java.util.StringJoiner(" + ");
            for (var term : expression) {
                terms.add(term.literal() ? RepoEmit.repositoryKeyJavaLiteral(self, term.text()) : "keys.apply(\"" + term.text() + "\")");
            }
            entries.add("java.util.Map.entry(\"" + path + "\", keys -> " + terms + ")");
        }
        method.append(entries);
    }

    public static String repositoryKeyJavaLiteral(SppService self, String token) {
        StringBuilder java = new StringBuilder(token.length());
        for (int index = 0; index < token.length(); index++) {
            char ch = token.charAt(index);
            if (ch == '\\') {
                int start = index++;
                if (token.charAt(index) == 'u') {
                    int end = index + 5;
                    int value = Integer.parseInt(token.substring(index + 1, end), 16);
                    // Java expands Unicode escapes before it recognizes string literals.
                    if (value < 256)
                        java.append(String.format("\\%03o", value));
                    else
                        java.append(token, start, end);
                    index = end - 1;
                } else {
                    java.append(token, start, index + 1);
                }
            } else if (ch == '\n') {
                java.append("\\n");
            } else if (ch == '\r') {
                java.append("\\r");
            } else {
                java.append(ch);
            }
        }
        return java.toString();
    }

    /**
     * Java for the blankable-key form of an entity key part declared with the APP {@code key} marker, or null.
     */
    public static String blankKeyLiteral(SppService self, String type, String path) {
        return blankKeyLiteral(self.declaringDomain, type, path);
    }

    private static String queryBlankKey(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target) {
        var path = self.scopeItem.queryPath(target);
        if (path == null) return blankKeyLiteral(self,
                com.servpp.lang.models.app.RepositoryHydrationRule.objectType(target.repositoryObjectPath()), target.getRepositoryObjectIdPath());
        var leaf = path.steps().getLast();
        return blankKeyLiteral(self.declaringDomain.getProject().getDomain(leaf.domain()), leaf.table().getEntity().getName(), path.field());
    }

    private static String blankKeyLiteral(SppDomain domain, String type, String path) {
        if (domain == null || type == null || path == null || path.isEmpty() || path.contains(".") || path.startsWith("@"))
            return null;
        var policy = com.servpp.lang.models.app.BlankPolicy.declaredKey(domain, type, path);
        if (policy == null || !(domain.getSppClass(type) instanceof SppClass owner) || owner.getField(path) == null)
            return null;
        return "new com.servpp.service.repository.BlankKey(" + policy.readsNull() + ", " + policy.readsEmpty() + ", " + policy.readsSpaces() + ", " + policy.canonicalJava(owner.getField(path)) + ")";
    }

    public static String blankKeyArgument(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target) {
        String literal = RepoEmit.queryBlankKey(self, target);
        return literal == null ? "" : ", " + literal;
    }

    public static void appendRepositoryHydrationRule(SppService self, StringBuilder method, com.servpp.lang.models.app.RepositoryHydrationRule rule) {
        if (!rule.queryForm() && rule.keyTargets().size() == 1) {
            com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target = rule.firstKey();
            if (target.objectPath().equals(target.repositoryObjectPath()) && RepoEmit.blankKeyArgument(self, target).isEmpty()) {
                method.append("new HydrationRule(\"").append(self.getFuncName()).append("\", ").append(rule.argumentIndex()).append(", \"").append(rule.getObjectType()).append("\", \"").append(rule.getObjectIdPath()).append("\", \"").append(RepoEmit.repositoryParticipantTarget(self, rule)).append("\", ").append(rule.repositoryName() == null ? "null" : "\"" + rule.repositoryName() + "\"").append(", ").append(rule.appDdlInferred()).append(", ").append(rule.sourceHint() == null ? "null" : "\"" + rule.sourceHint() + "\"").append(")");
                return;
            }
            method.append("new HydrationRule(\"").append(self.getFuncName()).append("\", \"").append(rule.getObjectType()).append("\", List.of(new HydrationRule.KeyTarget(").append(target.argumentIndex()).append(", \"").append(target.getObjectType()).append("\", \"").append(target.getObjectIdPath()).append("\", \"").append(target.getRepositoryObjectIdPath()).append("\"").append(RepoEmit.blankKeyArgument(self, target)).append(")), \"").append(RepoEmit.repositoryParticipantTarget(self, rule)).append("\", ").append(rule.repositoryName() == null ? "null" : "\"" + rule.repositoryName() + "\"").append(", ").append(rule.appDdlInferred()).append(", ").append(rule.sourceHint() == null ? "null" : "\"" + rule.sourceHint() + "\"").append(")");
            return;
        }
        method.append("new HydrationRule(\"").append(self.getFuncName()).append("\", \"").append(rule.getObjectType()).append("\", List.of(");
        for (int i = 0; i < rule.keyTargets().size(); i++) {
            com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target = rule.keyTargets().get(i);
            method.append("new HydrationRule.KeyTarget(").append(target.argumentIndex()).append(", \"").append(target.getObjectType()).append("\", \"").append(target.getObjectIdPath()).append("\", \"").append(target.getRepositoryObjectIdPath()).append("\"").append(RepoEmit.blankKeyArgument(self, target)).append(")");
            if (target.op() != com.servpp.lang.models.app.RepositoryHydrationRule.Op.EQ) {
                method.append(".condition(\"").append(target.op()).append("\", ").append(target.tuple()).append(")");
            }
            if (target.isConstant())
                method.append(".constant(").append(target.constant()).append(")");
            if (i < rule.keyTargets().size() - 1) {
                method.append(", ");
            }
        }
        method.append("), \"").append(RepoEmit.repositoryParticipantTarget(self, rule)).append("\", ").append(rule.repositoryName() == null ? "null" : "\"" + rule.repositoryName() + "\"").append(", ").append(rule.appDdlInferred()).append(", ").append(rule.sourceHint() == null ? "null" : "\"" + rule.sourceHint() + "\"").append(")");
        if (rule.queryForm()) {
            method.append(".query(").append(rule.limit());
            if (rule.descending())
                method.append(", true");
            method.append(")");
        }
    }

    public static void appendObjectSnapshotTiming(SppService self, StringBuilder method, com.servpp.lang.models.app.ObjectSnapshotRule rule) {
        if (rule.timing() == com.servpp.lang.models.app.ObjectSnapshotRule.Timing.afterCommit) {
            return;
        }
        method.append(", ObjectSnapshotRule.Timing.").append(RepoEmit.objectSnapshotRuntimeTimingName(self, rule.timing()));
    }

    public static void appendObjectSnapshotTimingAndRepository(SppService self, StringBuilder method, com.servpp.lang.models.app.ObjectSnapshotRule rule) {
        if (rule.repositoryName() != null) {
            method.append(", ObjectSnapshotRule.Timing.").append(RepoEmit.objectSnapshotRuntimeTimingName(self, rule.timing())).append(", \"").append(rule.repositoryName()).append("\"");
            return;
        }
        RepoEmit.appendObjectSnapshotTiming(self, method, rule);
    }

    public static String objectSnapshotRuntimeTimingName(SppService self, com.servpp.lang.models.app.ObjectSnapshotRule.Timing timing) {
        return switch(timing) {
            case before ->
                "BEFORE";
            case after ->
                "AFTER";
            case commit ->
                "COMMIT";
            case afterCommit ->
                "AFTER_COMMIT";
        };
    }

    public static void appendObjectSnapshotIdPaths(SppService self, StringBuilder method, com.servpp.lang.models.app.ObjectSnapshotRule rule) {
        if (rule.objectIdPaths().size() == 1) {
            method.append("\"").append(rule.getObjectIdPath()).append("\"");
            return;
        }
        method.append("List.of(");
        for (int i = 0; i < rule.objectIdPaths().size(); i++) {
            if (i > 0) {
                method.append(", ");
            }
            method.append("\"").append(rule.objectIdPaths().get(i)).append("\"");
        }
        method.append(")");
    }

    /** The generated class of the stored form of an APP table (generator and runtime agree on this name). */
    public static String tableClassName(String businessType) { return businessType + "Table"; }

    /** The simple name of a domain's generated table list; generated atomic services name it so hosts need no classpath list. */
    public static String tablesSimpleName(String domain) {
        return (domain.isEmpty() ? domain : Character.toUpperCase(domain.charAt(0)) + domain.substring(1)) + "Tables";
    }

    /** The generated list of a domain's APP tables, {@code <basePackage>.<domain>.repo.<Domain>Tables} (written for every domain). */
    public static String tablesClassName(String domain, String basePackage) {
        return basePackage + "." + domain + ".repo." + tablesSimpleName(domain);
    }

    /**
     * The wiring statement of a domain's APP tables for {@code <App>Application} (S7 emits it right after the repository is
     * constructed): {@code <repositoryExpr>.useTables(new <Domain>Tables().tables());}. The tables carry their DDL, so the
     * same list also creates the schema ({@code JdbcAppDdlSchemaManager.ensureTables(dataSource, tables)}).
     */
    public static String applicationTablesStatement(com.servpp.lang.models.SppDomain domain, String basePackage, String repositoryExpr) {
        return repositoryExpr + ".useTables(new " + tablesClassName(domain.getName(), basePackage) + "().tables());";
    }

    /**
     * The whole repository wiring of an application's domains for {@code <App>Application}: gathers every domain's
     * generated tables, creates their schema from the emitted DDL on {@code dataSourceExpr}, and hands them to the
     * repository {@code repositoryExpr} (already constructed). Statements are separated by new lines.
     */
    public static String applicationRepositoryStatements(java.util.List<com.servpp.lang.models.SppDomain> domains, String basePackage,
                                                         String dataSourceExpr, String repositoryExpr) {
        var j = new StringBuilder("var $sppTables = new java.util.ArrayList<com.servpp.service.repository.TableOps>();\n");
        for (var domain : domains)
            j.append("$sppTables.addAll(new ").append(tablesClassName(domain.getName(), basePackage)).append("().tables());\n");
        j.append("com.servpp.service.repository.TableOps.createTables(").append(dataSourceExpr).append(", $sppTables);\n");
        j.append(repositoryExpr).append(".useTables($sppTables);\n");
        return j.toString();
    }

    private static final String MODEL_IMPLEMENTS = " implements com.servpp.service.ngr.SppModel";

    /**
     * The native pojo template with the storage identity of the model (after S4's typed model access): a private field
     * the repository keeps equal to the identity of the model's own business type, read by generated code with
     * {@link #storageIdentity(String)}. Not a property: Jackson, sppEach, copies and equality do not see it.
     */
    public static String modelIdentityTemplate(String pojo) {
        if (!pojo.contains(MODEL_IMPLEMENTS)) throw new IllegalStateException("MODEL_TEMPLATE_UNEXPECTED: SppModel declaration");
        pojo = pojo.replace(MODEL_IMPLEMENTS, MODEL_IMPLEMENTS + ", com.servpp.service.repository.StorageIdentified");
        int end = pojo.lastIndexOf('}');
        return pojo.substring(0, end) + """

  // ---- storage identity of the stored row (S3) ----
  private String $sppStorageIdentity;

  @Override
  public String sppStorageIdentity() { return com.servpp.service.repository.StorageIdentified.checked($sppStorageIdentity); }

  @Override
  public void sppStorageIdentity(String identity) { $sppStorageIdentity = identity; }
""" + pojo.substring(end);
    }

    /** The typed read of the storage identity of a generated model expression (null when it has none). */
    public static String storageIdentity(String modelExpression) {
        return "(" + modelExpression + " == null ? null : " + modelExpression + ".sppStorageIdentity())";
    }
}
