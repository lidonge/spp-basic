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
        }
        if (self.hasRepositoryHydrationRules()) {
            interfaces.append(", RepositoryHydrationRuleProvider");
        }
        return interfaces.toString();
    }

    public static String getPersistenceInterface(SppService self) {
        return self.hasPersistenceRules() ? ", com.servpp.service.repository.RepositoryWriteRuleProvider" : "";
    }

    public static String getPersistenceRuleMethods(SppService self) {
        if (!self.hasPersistenceRules()) {
            return "";
        }
        String prefix = "com.servpp.service.repository.";
        java.util.List<String> rules = new java.util.ArrayList<>();
        for (var rule : self.scopeItem.getPersistenceRules()) {
            var version = self.scopeItem.getPersistenceVersions().stream().filter(v -> v.proposed().argumentIndex() == rule.argumentIndex()).findFirst().orElse(null);
            String guard = version == null ? "null" : "new " + prefix + "RepositoryWriteRule.VersionCheck(" + version.expected().argumentIndex() + ", \"" + version.expected().getObjectIdPath() + "\", \"" + version.proposed().getObjectIdPath() + "\", " + version.advanceVersion() + ")";
            String keys = rule.keys().stream().map(k -> "\"" + (k.getObjectType().equals(rule.objectType()) ? k.getObjectIdPath() : "@performer:" + k.objectPath()) + "\"").collect(Collectors.joining(", ", "java.util.List.of(", ")"));
            var projection = self.persistenceProjections.get(rule.argumentIndex());
            String projectionArgument = projection == null ? "" : ", new " + prefix + "RepositoryWriteRule.ArgumentProjection(" + self.getBasePackage() + "." + self.getDomainName() + ".model." + projection.player().getName() + ".class, " + projection.binding().javaFields() + ", " + projection.requiresPerformer() + ")";
            var blankKeys = new java.util.ArrayList<String>();
            String keyOwner = projection == null ? rule.objectType() : projection.player().getName();
            for (var key : rule.keys()) {
                if (!key.getObjectType().equals(rule.objectType()))
                    continue;
                String literal = RepoEmit.blankKeyLiteral(self, keyOwner, key.getObjectIdPath());
                if (literal != null)
                    blankKeys.add("\"" + key.getObjectIdPath() + "\", " + literal);
            }
            if (!blankKeys.isEmpty())
                projectionArgument = (projection == null ? ", null" : projectionArgument) + ", java.util.Map.of(" + String.join(", ", blankKeys) + ")";
            rules.add("new " + prefix + "RepositoryWriteRule(" + prefix + "RepositoryWriteRule.Operation." + (rule.operation().equals("insertIfAbsent") ? "INSERT_IF_ABSENT" : rule.operation().toUpperCase(java.util.Locale.ROOT)) + ", " + rule.argumentIndex() + ", \"" + rule.objectType() + "\", " + keys + ", " + guard + projectionArgument + ")");
        }
        return "    private java.util.function.Supplier<" + prefix + "ObjectRepository> $sppRepositorySupplier;\n" + "    @Override public void configureRepositoryWrites(java.util.function.Supplier<" + prefix + "ObjectRepository> repository) { this.$sppRepositorySupplier = repository; }\n" + "    @Override public Object getRepositoryTransactionResource() {\n" + "        if ($sppRepositorySupplier == null) throw new IllegalStateException(\"PERSISTENCE_REPOSITORY_REQUIRED\");\n" + "        return $sppRepositorySupplier.get().transactionResourceIdentity();\n    }\n" + "    @Override public void executeInRepositoryScope(Runnable action) {\n" + "        if ($sppRepositorySupplier == null) throw new IllegalStateException(\"PERSISTENCE_REPOSITORY_REQUIRED\");\n" + "        $sppRepositorySupplier.get().executeInTransaction(action);\n    }\n" + "    @Override public java.util.List<" + prefix + "RepositoryWriteRule> getRepositoryWriteRules() {\n" + "        return java.util.List.of(" + String.join(",\n                ", rules) + ");\n    }\n";
    }

    public static String getBusinessNumberAssignmentStatement(SppService self) {
        if (self.scopeItem == null)
            return "";
        return java.util.stream.Stream.concat(self.scopeItem.getBusinessNumbers().stream().map(number -> "        com.servpp.service.runtime.BusinessNumbering.assign(" + self.serviceBody.getLocalVar(number.target().argumentIndex()).getName() + ", \"" + number.target().getObjectIdPath() + "\", \"" + number.prefix() + "\");"), self.scopeItem.getRecordValues().stream().map(value -> "        " + com.servpp.lang.models.app.TechnicalServices.javaRecordInsert(self.serviceBody.getLocalVar(value.target().argumentIndex()).getName(), value))).collect(Collectors.joining("\n"));
    }

    public static String getPersistencePreparationStatement(SppService self) {
        if (!self.hasPersistenceRules()) {
            return "";
        }
        String arguments = self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", "));
        return "        var $sppPersistenceSession = com.servpp.service.repository.RepositoryWriteSession.prepare(" + "this.$sppRepositorySupplier, getRepositoryWriteRules(), new Object[]{" + arguments + "});";
    }

    public static String getPersistenceCompletionStatement(SppService self) {
        if (!self.hasPersistenceRules())
            return "";
        String owned = RoleEmit.ownedRolePersistenceStatement(self);
        return owned.isEmpty() ? "        $sppPersistenceSession.persist();" : "delete".equals(self.persistenceOperation) ? "        $sppPersistenceSession.persist();\n" + owned : owned + "\n        $sppPersistenceSession.persist();";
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

    public static String queryBindingsMethod(SppService self) {
        if (self.scopeItem == null || !self.scopeItem.hasQueryBindings())
            return "";
        var method = new StringBuilder("    @Override\n    public java.util.List<com.servpp.service.query.QueryBinding> getQueryBindings() {\n        return java.util.List.of(\n");
        var rules = self.scopeItem.getQueryBindings();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            method.append("                new com.servpp.service.query.QueryBinding(\"").append(self.getFuncName()).append("\", \"").append(RoleEmit.escapeJava(self, rule.provider())).append("\", \"").append(RoleEmit.escapeJava(self, rule.reference())).append("\", ").append(rule.argumentIndex()).append(", \"").append(RoleEmit.escapeJava(self, rule.member())).append("\")").append(i < rules.size() - 1 ? ",\n" : "\n");
        }
        return method.append("        );\n    }\n\n").toString();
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
            method.append("    @Override\n");
            method.append("    public List<HydrationRule> getRepositoryHydrationRules() {\n");
            method.append("        return List.of(\n");
            List<com.servpp.lang.models.app.RepositoryHydrationRule> rules = self.scopeItem.getRepositoryHydrationRules();
            for (int i = 0; i < rules.size(); i++) {
                com.servpp.lang.models.app.RepositoryHydrationRule rule = rules.get(i);
                method.append("                ");
                RepoEmit.appendRepositoryHydrationRule(self, method, rule);
                RepoEmit.appendRepositoryKeyRewrites(self, method, rule);
                var projection = self.repositoryResultProjections.get(rule.responseMethodName());
                if (projection != null) {
                    method.append(".projectResult(").append(self.getBasePackage()).append(".").append(self.getDomainName()).append(".model.").append(projection.source().getName()).append(".class, ").append(projection.javaFields()).append(")");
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
            method.append("        );\n");
            method.append("    }\n\n");
        }
        return method.toString();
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
        if (self.declaringDomain == null || type == null || path == null || path.isEmpty() || path.contains(".") || path.startsWith("@"))
            return null;
        var policy = com.servpp.lang.models.app.BlankPolicy.declaredKey(self.declaringDomain, type, path);
        if (policy == null || !(self.declaringDomain.getSppClass(type) instanceof SppClass owner) || owner.getField(path) == null)
            return null;
        return "new com.servpp.service.repository.BlankKey(" + policy.readsNull() + ", " + policy.readsEmpty() + ", " + policy.readsSpaces() + ", " + policy.canonicalJava(owner.getField(path)) + ")";
    }

    public static String blankKeyArgument(SppService self, com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target) {
        String literal = RepoEmit.blankKeyLiteral(self, com.servpp.lang.models.app.RepositoryHydrationRule.objectType(target.repositoryObjectPath()), target.getRepositoryObjectIdPath());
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

    /** The generated list of a domain's APP tables, {@code <basePackage>.<domain>.repo.<Domain>Tables} (written for every domain). */
    public static String tablesClassName(String domain, String basePackage) {
        String simple = domain.isEmpty() ? domain : Character.toUpperCase(domain.charAt(0)) + domain.substring(1);
        return basePackage + "." + domain + ".repo." + simple + "Tables";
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
}
