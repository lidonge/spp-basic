package com.servpp.lang.general.app;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppParameter;
import com.servpp.lang.models.SharedPlayerBinding;
import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.models.SppRoleMapper;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.AppColumn;
import com.servpp.lang.models.app.QueryBindingRule;
import com.servpp.lang.models.app.AppForeign;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.lang.models.app.AppIndex;
import com.servpp.lang.models.app.AppTable;
import com.servpp.lang.models.app.AppTables;
import com.servpp.lang.models.app.AnnotationDefine;
import com.servpp.lang.models.app.InferredObjectSnapshotRule;
import com.servpp.lang.models.app.ScopeDefine;
import com.servpp.lang.models.app.ScopeItem;
import com.servpp.lang.models.app.ObjectSnapshotRule;
import com.servpp.lang.models.app.RepositoryHydrationRule;
import com.servpp.lang.models.app.RepositoryQueryPath;
import com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget;
import com.servpp.lang.models.app.RepositoryHydrationRule.KeyTerm;
import com.servpp.lang.models.app.RepositoryHydrationRule.Op;
import com.servpp.lang.models.app.PersistenceRule;
import com.servpp.lang.models.app.PersistenceVersion;
import com.servpp.lang.models.app.RuleBlock;
import com.servpp.lang.models.app.SppFieldReference;
import com.servpp.lang.models.app.TccReservationRule;
import com.servpp.lang.antlr.AppParser;
import org.antlr.v4.runtime.ParserRuleContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * @author lidong@date 2023-11-22@version 1.0
 */
public interface IScopeHandler extends IApplicationHandler {
    @Override
    default void enterScope(AppParser.ScopeContext ctx){
        RuleBlock currentRuleBlock = getCurrentRuleBlock();
        currentRuleBlock.setCurrentAnnotatable(currentRuleBlock.getAppScope());
    }

    @Override
    default void enterLocalBody(AppParser.LocalBodyContext ctx){
        getCurrentRuleBlock().getAppScope()._addLocalScope(new ScopeDefine());
    }
    @Override
    default void enterRemoteBody(AppParser.RemoteBodyContext ctx){
        getCurrentRuleBlock().getAppScope()._addRemoteScope(new ScopeDefine());
    }

    @Override
    default void enterInParameter(AppParser.InParameterContext ctx){
        String headerName = ctx.getChild(1).getText();
        RuleBlock ruleBlock = getCurrentRuleBlock();
        AppHeader appHeader = ruleBlock.newOrExistAppHeader(headerName);
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        scopeDefine.setIn(appHeader);
    }

    @Override
    default void enterOutParameter(AppParser.OutParameterContext ctx){
        String headerName = ctx.getChild(1).getText();
        RuleBlock ruleBlock = getCurrentRuleBlock();
        AppHeader appHeader = ruleBlock.newOrExistAppHeader(headerName);
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        scopeDefine.setOut(appHeader);
    }

    @Override
    default void enterScopeItem(AppParser.ScopeItemContext ctx){
        if (ctx.tccResourceBlock() != null) {
            return;
        }
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        var item = new ScopeItem();
        item.setSourceLocation(getAntlrFile() + ":" + ctx.getStart().getLine());
        scopeDefine.addScopeItem(item);
    }

    @Override
    default void exitScopeItem(AppParser.ScopeItemContext ctx) {
        ScopeDefine scope = getLastElement(getCurrentRuleBlock().getAppScope().getScopelist());
        ScopeItem item = getLastElement(scope.getScopeItems());
        if (item.getTransactionType() == IConstance.TransactionType.quantum && item.getResourceId() != null
                && item.getQuantumConservationAttributeIds().isEmpty() && item.getPersistenceRules().isEmpty()) {
            logSppError(ctx, "Quantum resource " + item.getResourceId()
                    + " must declare at least two conserved quantum attributes, or bind a persistence-only service.");
        }
    }

    @Override
    default void enterTccResourceBlock(AppParser.TccResourceBlockContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = new ScopeItem();
        scopeItem.setTransactionType(IConstance.TransactionType.tcc);
        scopeItem.setResourceId(ctx.Identifier().getText());
        scopeDefine.addScopeItem(scopeItem);
    }

    @Override
    default void exitTccResourceBlock(AppParser.TccResourceBlockContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        if (!scopeItem.getResourceServiceNames().isEmpty()
                && scopeItem.getResourceServiceNames().size() != 2) {
            logSppError(ctx, "TCC resource " + scopeItem.getResourceId()
                    + " must declare confirm and cancel services when lifecycle services are provided.");
        }
    }

    @Override
    default void enterTccResourceBlockReserve(AppParser.TccResourceBlockReserveContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        addTccReservationRule(ctx, scopeItem,
                ctx.qualifiedName(0).getText(), ctx.qualifiedName(1).getText());
    }

    @Override
    default void exitTccResourceBlockReserve(AppParser.TccResourceBlockReserveContext ctx) {
    }

    @Override
    default void enterTccResourceBlockConfirm(AppParser.TccResourceBlockConfirmContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.addResourceArgumentName(ctx.Identifier().getText());
        scopeItem.addResourceServiceName(ctx.Identifier().getText());
    }

    @Override
    default void exitTccResourceBlockConfirm(AppParser.TccResourceBlockConfirmContext ctx) {
    }

    @Override
    default void enterTccResourceBlockCancel(AppParser.TccResourceBlockCancelContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.addResourceArgumentName(ctx.Identifier().getText());
        scopeItem.addResourceServiceName(ctx.Identifier().getText());
    }

    @Override
    default void exitTccResourceBlockCancel(AppParser.TccResourceBlockCancelContext ctx) {
    }

    @Override
    default void enterTccResourceBlockSnapshot(AppParser.TccResourceBlockSnapshotContext ctx) {
    }

    @Override
    default void exitTccResourceBlockSnapshot(AppParser.TccResourceBlockSnapshotContext ctx) {
    }

    @Override
    default void enterAsycnModifier(AppParser.AsycnModifierContext ctx){
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.setAsync(true);
        scopeItem.addAsyncModifierName(ctx.getText());
    }

    @Override
    default void enterTransModifier(AppParser.TransModifierContext ctx){
        TransactionType type = IConstance.TransactionType.valueOf(ctx.getChild(0).getText());
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.setTransactionType(type);
        if (type == IConstance.TransactionType.quantum && scopeItem.getService() != null) {
            scopeItem.getService().setQuantumService(true);
        }
    }

    @Override
    default void enterResourceModifier(AppParser.ResourceModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.setResourceId(ctx.Identifier().getText());
        for (AppParser.QualifiedNameContext qualifiedName : ctx.qualifiedName()) {
            String value = qualifiedName.getText();
            scopeItem.addResourceArgumentName(value);
            if (scopeItem.getTransactionType() == IConstance.TransactionType.quantum) {
                validateQuantumResourceAttribute(ctx, value);
                scopeItem.addQuantumConservationAttributeId(value);
            } else if (scopeItem.getTransactionType() == IConstance.TransactionType.tcc) {
                scopeItem.addResourceServiceName(value);
            }
        }
        if (scopeItem.getTransactionType() == IConstance.TransactionType.tcc
                && !scopeItem.getResourceServiceNames().isEmpty()
                && scopeItem.getResourceServiceNames().size() != 2) {
            logSppError(ctx, "TCC resource " + scopeItem.getResourceId()
                    + " must declare confirm and cancel services when lifecycle services are provided.");
        }
    }

    @Override
    default void exitResourceModifier(AppParser.ResourceModifierContext ctx) {
    }

    @Override
    default void enterTccReservationModifier(AppParser.TccReservationModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        String source = ctx.qualifiedName(0).getText();
        String target = ctx.qualifiedName(1).getText();
        addTccReservationRule(ctx, scopeItem, source, target);
    }

    @Override
    default void exitTccReservationModifier(AppParser.TccReservationModifierContext ctx) {
    }

    default void addTccReservationRule(ParserRuleContext ctx, ScopeItem scopeItem, String source, String target) {
        scopeItem.addTccReservationRule(new TccReservationRule(source, target));
        validateTccReservationSourceAttribute(ctx, source);
        validateTccReservationTargetAttribute(ctx, target);
        validateTccReservationBusinessType(ctx, source, target);
        validateTccReservationAttributeTypes(ctx, source, target);
        validateTccReservationTargetNotQuantum(ctx, target);
        if (scopeItem.getTransactionType() != IConstance.TransactionType.tcc) {
            logSppError(ctx, "TCC reservation " + source + " -> " + target
                    + " must be declared on a TCC resource service.");
        }
    }

    default void validateTccReservationSourceAttribute(ParserRuleContext ctx, String qualifiedName) {
        if (getQualifiedField(ctx, null, qualifiedName) == null) {
            logSppError(ctx, "TCC reservation source attribute " + qualifiedName
                    + " must refer to an existing field.");
        }
    }

    default void validateTccReservationTargetAttribute(ParserRuleContext ctx, String qualifiedName) {
        if (getQualifiedField(ctx, null, qualifiedName) != null) {
            logSppError(ctx, "TCC reservation target attribute " + qualifiedName
                    + " must be declared as an APP DDL platform column, not a .spp business field.");
            return;
        }
        AppColumn appColumn = getAppDdlColumn(ctx, qualifiedName);
        if (appColumn != null) {
            if (appColumn.isPrimaryKey()) {
                logSppError(ctx, "TCC reservation target attribute " + qualifiedName
                        + " must not be an APP DDL primary key column.");
            }
            if (appColumn.isObjectBacked()) {
                logSppError(ctx, "TCC reservation target attribute " + qualifiedName
                        + " must be an APP DDL platform column, but it is object-backed.");
            }
            return;
        }
        logSppError(ctx, "TCC reservation target attribute " + qualifiedName
                + " must refer to an APP DDL platform column.");
    }

    default void validateTccReservationBusinessType(ParserRuleContext ctx, String source,
                                                    String target) {
        String sourceRoot = qualifiedNameRoot(source);
        String targetRoot = qualifiedNameRoot(target);
        if (sourceRoot != null && targetRoot != null && !sourceRoot.equals(targetRoot)) {
            logSppError(ctx, "TCC reservation " + source + " -> " + target
                    + " must keep source and target on the same business type.");
        }
    }

    default void validateTccReservationAttributeTypes(ParserRuleContext ctx, String source,
                                                      String target) {
        String sourceType = tccReservationAttributeType(ctx, source);
        String targetType = tccReservationAttributeType(ctx, target);
        if (sourceType == null || targetType == null || sourceType.equals(targetType)) {
            return;
        }
        logSppError(ctx, "TCC reservation " + source + " -> " + target
                + " must use matching attribute types, but source is "
                + sourceType + " and target is " + targetType + ".");
    }

    default void validateTccReservationTargetNotQuantum(ParserRuleContext ctx, String target) {
        SppFieldReference fieldReference = getQualifiedField(ctx, null, target);
        if (fieldReference != null && fieldReference.getSppField() != null
                && fieldReference.getSppField().isQuantum()) {
            logSppError(ctx, "TCC reservation target attribute " + target
                    + " must not refer to a quantum field; reservation state belongs to APP DDL"
                    + " platform columns or TCC platform state.");
        }
    }

    default String tccReservationAttributeType(ParserRuleContext ctx, String qualifiedName) {
        SppFieldReference fieldReference = getQualifiedField(ctx, null, qualifiedName);
        if (fieldReference != null && fieldReference.getSppField() != null
                && fieldReference.getSppField().getType() != null) {
            return fieldReference.getSppField().getType().getName();
        }
        AppColumn appColumn = getAppDdlColumn(ctx, qualifiedName);
        if (appColumn != null && appColumn.getType() != null) {
            return appColumn.getType().getName();
        }
        return null;
    }

    default String qualifiedNameRoot(String qualifiedName) {
        int separator = qualifiedName.indexOf('.');
        if (separator <= 0) {
            return null;
        }
        return qualifiedName.substring(0, separator);
    }

    default AppColumn getAppDdlColumn(ParserRuleContext ctx, String qualifiedName) {
        int separator = qualifiedName.indexOf('.');
        if (separator <= 0 || separator == qualifiedName.length() - 1) {
            return null;
        }
        String businessType = qualifiedName.substring(0, separator);
        String columnName = qualifiedName.substring(separator + 1);
        if (columnName.contains(".")) {
            return null;
        }
        for (AppTables appTables : getCurrentRuleBlock().getAppTables()) {
            for (AppTable appTable : appTables.getAppTableList()) {
                if (appTable.getEntity() == null
                        || !businessType.equals(appTable.getEntity().getName())) {
                    continue;
                }
                for (AppColumn appColumn : appTable.getAppColumns()) {
                    if (columnName.equals(appColumn.getName())) {
                        return appColumn;
                    }
                }
            }
        }
        return null;
    }

    default void validateQuantumResourceAttribute(AppParser.ResourceModifierContext ctx, String qualifiedName) {
        SppFieldReference fieldReference = getQualifiedField(ctx, null, qualifiedName);
        if (fieldReference == null) {
            return;
        }
        SppField field = fieldReference.getSppField();
        if (!field.isQuantum()) {
            logSppError(ctx, "Quantum resource attribute " + qualifiedName
                    + " must refer to a quantum field.");
        }
    }

    @Override
    default void enterNamedSnapshotTarget(AppParser.NamedSnapshotTargetContext ctx) {
        ScopeItem item = getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems());
        item.addObjectSnapshotRule(new ObjectSnapshotRule(ObjectSnapshotRule.Source.argument, -1,
                ctx.getText(), snapshotTiming(ctx), snapshotRepositoryName(ctx)));
    }

    @Override default void exitNamedSnapshotTarget(AppParser.NamedSnapshotTargetContext ctx) { }

    @Override
    default void enterCurrentSnapshotTarget(AppParser.CurrentSnapshotTargetContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        ObjectSnapshotRule rule = new ObjectSnapshotRule(ObjectSnapshotRule.Source.current,
                -1, ctx.qualifiedName().getText(), snapshotTiming(ctx), snapshotRepositoryName(ctx));
        scopeItem.addObjectSnapshotRule(rule);
        validateSnapshotObjectPath(ctx, rule);
    }

    @Override
    default void enterTransactionSnapshotTarget(AppParser.TransactionSnapshotTargetContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.addObjectSnapshotRule(new ObjectSnapshotRule(ObjectSnapshotRule.Source.transaction,
                -1, "TransactionSnapshot.globalSerialNumber", List.of("globalSerialNumber"),
                snapshotTiming(ctx), snapshotRepositoryName(ctx)));
    }

    @Override
    default void enterInferredSnapshotTarget(AppParser.InferredSnapshotTargetContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.addInferredObjectSnapshotRule(new InferredObjectSnapshotRule(ctx.Identifier().getText(),
                null, null, snapshotTiming(ctx), scopeItem.getObjectSnapshotRules().size(),
                snapshotRepositoryName(ctx)));
    }

    @Override
    default void enterInferredSnapshotByTypeTarget(AppParser.InferredSnapshotByTypeTargetContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.addInferredObjectSnapshotRule(new InferredObjectSnapshotRule(ctx.Identifier(0).getText(),
                ctx.Identifier(1).getText(), null, snapshotTiming(ctx), scopeItem.getObjectSnapshotRules().size(),
                snapshotRepositoryName(ctx)));
    }

    @Override
    default void enterInferredSnapshotByIndexTarget(AppParser.InferredSnapshotByIndexTargetContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.addInferredObjectSnapshotRule(new InferredObjectSnapshotRule(ctx.Identifier(0).getText(),
                null, ctx.Identifier(1).getText(), snapshotTiming(ctx), scopeItem.getObjectSnapshotRules().size(),
                snapshotRepositoryName(ctx)));
    }

    default ObjectSnapshotRule.Timing snapshotTiming(AppParser.SnapshotTargetContext ctx) {
        if (ctx.getParent() instanceof AppParser.SnapshotModifierContext snapshotModifier
                && snapshotModifier.snapshotTiming() != null) {
            return ObjectSnapshotRule.Timing.valueOf(snapshotModifier.snapshotTiming().getText());
        }
        if (ctx.getParent() instanceof AppParser.TccResourceBlockSnapshotContext snapshotModifier
                && snapshotModifier.snapshotTiming() != null) {
            return ObjectSnapshotRule.Timing.valueOf(snapshotModifier.snapshotTiming().getText());
        }
        return ObjectSnapshotRule.Timing.afterCommit;
    }

    default String snapshotRepositoryName(AppParser.SnapshotTargetContext ctx) {
        AppParser.SnapshotUsingContext using = null;
        if (ctx.getParent() instanceof AppParser.SnapshotModifierContext snapshotModifier) {
            using = snapshotModifier.snapshotUsing();
        } else if (ctx.getParent() instanceof AppParser.TccResourceBlockSnapshotContext snapshotModifier) {
            using = snapshotModifier.snapshotUsing();
        }
        return using == null ? null : using.Identifier().getText();
    }

    @Override
    default void enterCompensateModifier(AppParser.CompensateModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        for (var identifier : ctx.Identifier()) {
            scopeItem.addCompensationServiceName(identifier.getText());
        }
    }

    @Override
    default void exitCompensateModifier(AppParser.CompensateModifierContext ctx) {
    }

    @Override
    default void enterRemoteCompensateModifier(AppParser.RemoteCompensateModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        for (var identifier : ctx.Identifier()) {
            scopeItem.addRemoteCompensationServiceName(identifier.getText());
        }
    }

    @Override
    default void exitRemoteCompensateModifier(AppParser.RemoteCompensateModifierContext ctx) {
    }

    @Override
    default void enterIrreversibleModifier(AppParser.IrreversibleModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        getLastElement(scopeDefine.getScopeItems()).setIrreversible(true);
    }

    @Override
    default void exitIrreversibleModifier(AppParser.IrreversibleModifierContext ctx) {
    }

    @Override
    default void enterRepositoryQueryModifier(AppParser.RepositoryQueryModifierContext ctx) {
        ScopeItem item = getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems());
        item.getPendingRepositoryQueries().add(ctx);
        if (ctx.children.stream().anyMatch(child -> "for".equals(child.getText()))) item.declareRepositoryReadLock();
        if (ctx.optionalWord != null) item.declareOptionalRepository();
    }

    @Override default void exitRepositoryQueryModifier(AppParser.RepositoryQueryModifierContext ctx) { }

    @Override
    default void enterQueryBindingModifier(AppParser.QueryBindingModifierContext ctx) {
        getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems())
                .getPendingQueryBindings().add(ctx);
    }

    @Override default void exitQueryBindingModifier(AppParser.QueryBindingModifierContext ctx) { }
    @Override default void enterRepositoryWhere(AppParser.RepositoryWhereContext ctx) { }
    @Override default void exitRepositoryWhere(AppParser.RepositoryWhereContext ctx) { }
    @Override default void enterRepositoryFirst(AppParser.RepositoryFirstContext ctx) { }
    @Override default void exitRepositoryFirst(AppParser.RepositoryFirstContext ctx) { }
    @Override default void enterQueryAnd(AppParser.QueryAndContext ctx) { }
    @Override default void exitQueryAnd(AppParser.QueryAndContext ctx) { }
    @Override default void enterQueryComparison(AppParser.QueryComparisonContext ctx) { }
    @Override default void exitQueryComparison(AppParser.QueryComparisonContext ctx) { }
    @Override default void enterQueryIn(AppParser.QueryInContext ctx) { }
    @Override default void exitQueryIn(AppParser.QueryInContext ctx) { }
    @Override default void enterQueryTuple(AppParser.QueryTupleContext ctx) { }
    @Override default void exitQueryTuple(AppParser.QueryTupleContext ctx) { }

    private void resolveNamedTargets(ParserRuleContext ctx, ScopeItem item) {
        SppService service = item.getService();
        item.getPersistenceRules().replaceAll(rule -> {
            if (rule.keys().stream().noneMatch(KeyTarget::isUnresolved)) return rule;
            var keys = rule.keys().stream().map(key -> resolveNamedKey(ctx, service, key, true)).toList();
            return new PersistenceRule(rule.operation(), keys);
        });
        item.getPersistenceVersions().replaceAll(version -> new PersistenceVersion(
                resolveNamedKey(ctx, service, version.expected()), resolveNamedKey(ctx, service, version.proposed()),
                version.advanceVersion()));
        item.getBusinessNumbers().removeIf(number -> {
            var key = number.target();
            if (!key.isUnresolved() || namedParameter(service, key.getObjectType()) != null) return false;
            for (var array : com.servpp.lang.models.MemberStorage.mutations(service, true)) {
                if (!(array.getType() instanceof SppClass member) || !member.getName().equals(key.getObjectType())) continue;
                var field = member.getField(key.getObjectIdPath());
                if (field == null || !"String".equals(field.getType().getName()) || field.getBusinessMeaning() == null
                        || !number.prefix().matches("[A-Za-z0-9_-]+") || service.memberNumbers.putIfAbsent(key.objectPath(), number.prefix()) != null)
                    queryError(ctx, "APP_MEMBER_NUMBER", "Expected a business string of the inserted member and an alphanumeric prefix.");
                return true;
            }
            // An implicit CRUD service has no statements, so it appends no member; the number belongs to the appender.
            if (service.getExpressions() == null && getSppDomian().getSppClass(key.getObjectType()) instanceof SppClass) {
                queryError(ctx, "APP_MEMBER_NUMBER", "number(" + key.objectPath() + ") belongs on the service that appends the member (x.f += m); "
                        + service.getFuncName() + " appends none.");
                return true;
            }
            return false;
        });
        item.getBusinessNumbers().replaceAll(number ->
                new ScopeItem.BusinessNumber(resolveNamedKey(ctx, service, number.target()), number.prefix()));
        item.getObjectSnapshotRules().replaceAll(rule -> {
            if (rule.source() != ObjectSnapshotRule.Source.argument || rule.argumentIndex() >= 0) return rule;
            var target = resolveNamedKey(ctx, service, new KeyTarget(-1, rule.objectPath()));
            return new ObjectSnapshotRule(rule.source(), target.argumentIndex(), target.objectPath(),
                    rule.timing(), rule.repositoryName());
        });
        for (var query : item.getPendingRepositoryQueries()) {
            var rule = repositoryQuery(query, service, item);
            if (rule != null) item.addRepositoryHydrationRule(rule);
        }
        item.getPendingRepositoryQueries().clear();
        for (var binding : item.getPendingQueryBindings()) {
            String result = NameUtil.normalizeParticipantReference(binding.resultName.getText());
            String[] path = result.split("\\.", 2);
            SppLocalVar parameter = namedParameter(service, path[0]);
            SppParameter destination = parameter == null ? null : path.length == 1 ? parameter
                    : parameter.getArrayDimension() == 0 ? queryField(parameter.getType(), path[1]) : null;
            if (destination == null || !(destination.getType() instanceof SppClass)
                    || destination.getArrayDimension() > 1) {
                queryError(binding, "QUERY_RESULT", "A bound query result must name a participant or a participant collection.");
                continue;
            }
            String text = binding.reference.getText();
            String reference = text.substring(1, text.length() - 1);
            item.getQueryBindings().add(new QueryBindingRule(binding.provider.getText(), reference,
                    service.getServiceBody().getSppLocalVarList().indexOf(parameter), path.length == 1 ? "" : path[1],
                    (com.servpp.lang.models.SppClass) destination.getType(), destination.getArrayDimension() == 1));
        }
        item.getPendingQueryBindings().clear();
    }

    private KeyTarget resolveNamedKey(ParserRuleContext ctx, SppService service, KeyTarget key) {
        return resolveNamedKey(ctx, service, key, false);
    }

    private KeyTarget resolveNamedKey(ParserRuleContext ctx, SppService service, KeyTarget key, boolean write) {
        if (!key.isUnresolved()) return key;
        String parameter = key.getObjectType();
        String path = key.getObjectIdPath();
        var argument = namedParameter(service, parameter);
        if (argument == null || argument.getType() == null) {
            queryError(ctx, "APP_PARAMETER_UNKNOWN", "Unknown signature parameter " + parameter + ".");
            return key;
        }
        String type = argument.getType().getName();
        if (write && argument.getType() instanceof SppClass role && findAppTableByBusinessType(type) == null) {
            var player = SharedPlayerBinding.player(getSppDomian(), role);
            if (player != null && player != role && findAppTableByBusinessType(player.getName()) != null
                    && SharedPlayerBinding.resolvePlayerPatch(getSppDomian(), role, player) != null) type = player.getName();
        }
        var resolved = new KeyTarget(service.getServiceBody().getSppLocalVarList().indexOf(argument), type + "." + path);
        validateRepositoryObjectPath(ctx, resolved);
        return resolved;
    }

    private static SppLocalVar namedParameter(SppService service, String name) {
        String normalized = NameUtil.normalizeParticipantReference(name);
        var arguments = service.getServiceBody().getSppLocalVarList();
        for (var arg : arguments) if (arg.getName().equals(normalized)) return arg;
        for (var arg : arguments) if (arg.getParticipantWireName().equals(normalized)) return arg;
        var typeNames = arguments.stream().filter(arg -> arg.getType() != null
                && NameUtil.firstToLowerCase(NameUtil.participantName(arg.getType().getName(), arg.getArrayDimension()), true)
                .equals(normalized)).toList();
        return typeNames.size() == 1 ? typeNames.getFirst() : null;
    }

    private RepositoryHydrationRule repositoryQuery(AppParser.RepositoryQueryModifierContext ctx, SppService service, ScopeItem pending) {
        String result = NameUtil.normalizeParticipantReference(ctx.resultName.getText());
        String[] resultPath = result.split("\\.", 2);
        SppLocalVar parameter = namedParameter(service, resultPath[0]);
        SppParameter destination = parameter == null ? null : resultPath.length == 1 ? parameter
                : parameter.getArrayDimension() == 0 ? queryField(parameter.getType(), resultPath[1]) : null;
        if (destination == null || !(destination.getType() instanceof SppClass resultClass)
                || resultClass.getType() == IConstance.CompilationUnitType.Enum
                || destination.getArrayDimension() > 1) {
            queryError(ctx, "QUERY_RESULT", "Repository result must name a participant or a participant collection.");
            return null;
        }

        AppTable table = findAppTableByBusinessType(resultClass.getName());
        SppClass stored = resultClass;
        if (table == null && SharedPlayerBinding.player(getSppDomian(), resultClass) instanceof SppClass player
                && SharedPlayerBinding.resolve(getSppDomian(), player, resultClass) != null) {
            stored = player;
            var project = getSppDomian().getProject();
            var owner = project == null ? null : getCurrentRuleBlock().getRolePlays().stream()
                    .filter(play -> play.role().equals(resultClass.getName()))
                    .map(play -> project.getDomain(play.providerDomain())).filter(java.util.Objects::nonNull)
                    .findFirst().orElse(null);
            table = (owner == null ? getSppDomian() : owner).resolveAppTable(player.getName());
        }

        // A role's play and the provider's DDL can both follow this APP file.
        if (table == null && pending != null && resultClass.getType() == IConstance.CompilationUnitType.role) {
            getSppDomian().deferRoleQuery(() -> {
                var rule = repositoryQuery(ctx, service, null);
                if (rule != null) pending.addRepositoryHydrationRule(rule);
            });
            return null;
        }
        var where = ctx.repositoryWhere();
        int limit = 0;
        if (ctx.repositoryFirst() != null) {
            String literal = ctx.repositoryFirst().IntegerLiteral().getText();
            if (literal.matches("[0-9]+")) {
                try { limit = Integer.parseInt(literal); }
                catch (NumberFormatException ignored) { }
            }
            if (limit < 1 || destination.getArrayDimension() == 0 && limit != 1) {
                queryError(ctx.repositoryFirst(), "QUERY_LIMIT", "Use a positive decimal row limit, or first 1 for a scalar result.");
                return null;
            }
        }
        if (where == null && (limit != 0 || ctx.optionalWord != null
                || ctx.children.stream().anyMatch(child -> "for".equals(child.getText()))
                || destination.getArrayDimension() != 1)) {
            queryError(ctx, "QUERY_UNFILTERED", "An unfiltered repository read must target a reference-data collection.");
            return null;
        }

        if (where != null && limit == 0 && resultPath.length == 1 && destination.getArrayDimension() == 1
                && keyedByOwnElements(service, parameter, where))
            return elementKeyedQuery(ctx, service, parameter, stored, table, where);

        List<KeyTarget> targets = new ArrayList<>();
        int equalityCount = 0;
        Op tail = null;
        if (where != null) for (var term : where.queryTerm()) {
            List<String> columns;
            List<String> values;
            Op op;
            boolean tuple = term instanceof AppParser.QueryTupleContext;
            if (term instanceof AppParser.QueryComparisonContext comparison) {
                columns = List.of(comparison.column.getText());
                values = List.of(comparison.value.getText());
                op = queryOperator(comparison.op.getText());
            } else if (term instanceof AppParser.QueryInContext membership) {
                columns = List.of(membership.column.getText());
                values = List.of(membership.value.getText());
                op = Op.IN;
            } else {
                var range = (AppParser.QueryTupleContext) term;
                columns = range.leftColumns.stream().map(ParserRuleContext::getText).toList();
                values = range.rightValues.stream().map(ParserRuleContext::getText).toList();
                op = queryOperator(range.op.getText());
                if (columns.size() != values.size()) {
                    queryError(term, "QUERY_RANGE_ORDER", "Both sides of a tuple comparison must have the same arity.");
                    return null;
                }
            }
            if (tail != null) {
                String code = op == Op.EQ ? "QUERY_RANGE_ORDER" : op == Op.IN && tail == Op.IN ? "QUERY_IN_MULTIPLE"
                        : op != Op.IN && tail != Op.IN ? "QUERY_RANGE_MULTIPLE" : "QUERY_IN_RANGE_MIX";
                queryError(term, code, "Write equality conditions first, followed by at most one range or in condition.");
                return null;
            }
            if (op == Op.EQ) equalityCount++;
            else tail = op;
            for (int i = 0; i < columns.size(); i++) {
                KeyTarget target = repositoryQueryKey(term, service, stored, columns.get(i), values.get(i), op, tuple);
                if (target == null) return null;
                targets.add(target);
            }
        }
        boolean descending = ctx.repositoryFirst() != null && ctx.repositoryFirst().descendingWord != null;
        if (descending && (tail == null || tail == Op.IN)) {
            queryError(ctx.repositoryFirst(), "QUERY_RANGE_ORDER",
                    "Descending order requires a range comparison.");
            return null;
        }
        if (where != null) {
            // Reference owners and the distinction between current and snapshot facts are project-wide.
            if (table != null && (targets.stream().anyMatch(key -> key.getRepositoryObjectIdPath().contains("."))
                    || stored.getType() == IConstance.CompilationUnitType.role && getSppDomian().getMapsOfClass()
                        .values().stream().anyMatch(unit -> unit instanceof SppRoleMapper mapper && mapper.getRole() == resultClass))) {
                var root = table;
                getSppDomian().deferQueryPath(() -> bindQueryPaths(ctx, service, root, targets));
            } else if (!hasQueryIndex(ctx, stored.getName(), table,
                    targets.stream().map(KeyTarget::getRepositoryObjectIdPath).toList(), equalityCount)) return null;
        }

        String response = parameter.getName() + (resultPath.length == 1 ? "" : "." + resultPath[1]);
        String store = ctx.repositoryUsing() == null ? null : ctx.repositoryUsing().Identifier().getText();
        var rule = new RepositoryHydrationRule(stored.getName(), targets, response, store, false,
                null, Map.of(), limit, true, descending);
        if (ctx.repositoryKeyInterception() != null)
            rule = rule.withKeyRewrites(repositoryKeyRewrites(ctx.repositoryKeyInterception(), rule));
        return rule;
    }

    /** Every where-term compares a column with a field of the result collection itself: {@code where (k == rows.k)}. */
    private static boolean keyedByOwnElements(SppService service, SppLocalVar result, AppParser.RepositoryWhereContext where) {
        for (var term : where.queryTerm()) {
            if (!(term instanceof AppParser.QueryComparisonContext comparison) || !"==".equals(comparison.op.getText())) return false;
            String[] value = comparison.value.getText().split("\\.", 2);
            if (value.length != 2 || namedParameter(service, value[0]) != result) return false;
        }
        return true;
    }

    /**
     * {@code repository rows where (k == rows.k, ..) [for update] [optional]} on a participant collection: each element
     * carries its own key, so each element is read by the primary key it holds (an identity batch, not one filter). The
     * where-terms must name every primary-key column. At run time the elements are read in ascending key order (locks
     * are taken in that order, {@code for update}); an element that matches no row stays unidentified ({@code optional});
     * elements with the same key each read that one row.
     */
    private RepositoryHydrationRule elementKeyedQuery(AppParser.RepositoryQueryModifierContext ctx, SppService service,
                                                      SppLocalVar result, SppClass stored, AppTable table,
                                                      AppParser.RepositoryWhereContext where) {
        if (table == null) {
            queryError(ctx, "QUERY_KEYED_COLLECTION", "Repository " + stored.getName() + " must map to an APP DDL table with primary keys.");
            return null;
        }
        List<String> primary = table.getPrimaryKeys().stream().map(this::primaryKeyObjectPath).toList();
        Map<String, KeyTarget> byColumn = new LinkedHashMap<>();
        int index = service.getServiceBody().getSppLocalVarList().indexOf(result);
        for (var term : where.queryTerm()) {
            var comparison = (AppParser.QueryComparisonContext) term;
            String column = comparison.column.getText();
            String path = comparison.value.getText().split("\\.", 2)[1];
            SppField field = column.contains(".") ? null : stored.getField(column);
            SppParameter input = queryField(result.getType(), path);
            if (field == null || field.getArrayDimension() != 0 || !scalarQueryType(field.getType())) {
                queryError(term, "QUERY_COLUMN_UNKNOWN", "Unknown result column " + column + " on " + stored.getName() + ".");
                return null;
            }
            if (input == null || input.getArrayDimension() != 0 || !input.getType().getName().equals(field.getType().getName())) {
                queryError(term, "QUERY_PARAMETER_TYPE", "Expected " + field.getType().getName() + " for " + comparison.value.getText() + ".");
                return null;
            }
            if (byColumn.putIfAbsent(column, new KeyTarget(index, result.getType().getName() + "." + path,
                    stored.getName() + "." + column)) != null) {
                queryError(term, "QUERY_KEYED_COLLECTION", "Column " + column + " is compared twice.");
                return null;
            }
        }
        if (!byColumn.keySet().equals(new HashSet<>(primary))) {
            queryError(ctx, "QUERY_KEYED_COLLECTION", "A collection read by the keys of its own elements must compare every primary-key column "
                    + primary + " of " + stored.getName() + ", found " + byColumn.keySet() + ".");
            return null;
        }
        String store = ctx.repositoryUsing() == null ? null : ctx.repositoryUsing().Identifier().getText();
        var rule = new RepositoryHydrationRule(stored.getName(), primary.stream().map(byColumn::get).toList(),
                result.getName(), store, false, null, Map.of());
        if (ctx.repositoryKeyInterception() != null)
            rule = rule.withKeyRewrites(repositoryKeyRewrites(ctx.repositoryKeyInterception(), rule));
        validateRepositoryKeyObjectTypes(ctx, rule);
        return rule;
    }

    private KeyTarget repositoryQueryKey(ParserRuleContext ctx, SppService service, SppClass stored,
                                        String column, String value, Op op, boolean tuple) {
        SppField field = queryField(stored, column);
        if (field == null) {
            queryError(ctx, "QUERY_COLUMN_UNKNOWN", "Unknown result column " + column + " on " + stored.getName() + ".");
            return null;
        }
        if (field.getArrayDimension() != 0 || !scalarQueryType(field.getType())
                || op != Op.EQ && op != Op.IN && "boolean".equals(field.getType().getName())) {
            queryError(ctx, "QUERY_RANGE_TYPE", "Column " + column + " does not support " + op + ".");
            return null;
        }
        String[] reference = value.split("\\.", 2);
        var constant = op != Op.IN && reference.length == 1 ? getSppDomian().getConstants().get(value) : null;
        if (constant != null) {
            // a named business constant: compared as is, no parameter is read
            if (!scalarQueryType(constant.getType()) || !constant.getType().getName().equals(field.getType().getName())) {
                queryError(ctx, "QUERY_PARAMETER_TYPE", "Expected " + field.getType().getName() + " for constant " + value + ".");
                return null;
            }
            return new KeyTarget(0, stored.getName() + ".@constant", stored.getName() + "." + column, op, tuple, constant.getJavaValue());
        }
        if (op != Op.IN && reference.length == 1) {
            queryError(ctx, "QUERY_PARAMETER_TYPE", "Qualify the compared field with its signature parameter name: " + value + ".");
            return null;
        }
        var parameter = namedParameter(service, reference[0]);
        if (parameter == null) {
            queryError(ctx, "QUERY_PARAMETER_UNKNOWN", "Unknown signature parameter " + reference[0] + ".");
            return null;
        }
        SppParameter input = reference.length == 1 ? parameter : parameter.getArrayDimension() == 0
                ? queryField(parameter.getType(), reference[1]) : null;
        if (input == null || input.getArrayDimension() != (op == Op.IN ? 1 : 0)
                || !scalarQueryType(input.getType()) || !input.getType().getName().equals(field.getType().getName())) {
            queryError(ctx, op == Op.IN ? "QUERY_IN_ARGUMENT" : "QUERY_PARAMETER_TYPE",
                    "Expected " + field.getType().getName() + (op == Op.IN ? "[]" : "") + " for " + value + ".");
            return null;
        }
        String source = parameter.getType().getName() + "." + (reference.length == 1 ? "@value" : reference[1]);
        return new KeyTarget(service.getServiceBody().getSppLocalVarList().indexOf(parameter), source,
                stored.getName() + "." + column, op, tuple);
    }

    private static boolean scalarQueryType(SppCompilationUnit type) {
        return type != null && (java.util.Arrays.asList(IConstance.primaryTypes).contains(type.getName())
                || type.getType() == IConstance.CompilationUnitType.Enum);
    }

    private static SppField queryField(SppCompilationUnit type, String path) {
        if (!(type instanceof SppClass object)) return null;
        String[] parts = path.split("\\.", 2);
        SppField field = object.getField(parts[0]);
        if (parts.length == 1 || field == null) return field;
        return field.getArrayDimension() == 0 ? queryField(field.getType(), parts[1]) : null;
    }

    private void bindQueryPaths(ParserRuleContext ctx, SppService service, AppTable root, List<KeyTarget> targets) {
        var groups = new LinkedHashMap<List<RepositoryQueryPath.Step>, List<String>>();
        var equalities = new LinkedHashMap<List<RepositoryQueryPath.Step>, Integer>();
        for (var key : targets) {
            RepositoryQueryPath path;
            try {
                path = RepositoryQueryPath.resolve(getSppDomian(), root, key.getRepositoryObjectIdPath());
            } catch (IllegalArgumentException invalid) {
                queryError(ctx, "QUERY_COLUMN_UNKNOWN", invalid.getMessage());
                return;
            }
            if (!path.steps().isEmpty()) {
                if (key.op() != Op.EQ && key.op() != Op.IN) {
                    queryError(ctx, "QUERY_RANGE_TYPE", "Use equality or in for a joined query key.");
                    return;
                }
                var source = root;
                for (var step : path.steps()) {
                    var keys = step.association() == null ? step.mappedKeys() : List.of(step.association());
                    if (!keys.isEmpty() && !hasQueryIndex(ctx, source.getEntity().getName(), source, keys, keys.size())) return;
                    source = step.table();
                }
                service.getScopeItem().bindQueryPath(key, path);
            }
            groups.computeIfAbsent(path.steps(), ignored -> new ArrayList<>()).add(path.field());
            if (key.op() == Op.EQ) equalities.merge(path.steps(), 1, Integer::sum);
        }
        for (var group : groups.entrySet()) {
            var steps = group.getKey();
            var owner = steps.isEmpty() ? root : steps.getLast().table();
            if (!hasQueryIndex(ctx, owner.getEntity().getName(), owner, group.getValue(), equalities.getOrDefault(steps, 0))) return;
        }
    }

    private boolean hasQueryIndex(ParserRuleContext ctx, String type, AppTable table, List<String> columns,
                                  int equalities) {
        List<List<String>> indexes = new ArrayList<>();
        if (table != null) {
            var primary = new ArrayList<String>();
            table.getPrimaryKeys().stream().map(this::primaryKeyObjectPath).forEach(primary::add);
            table.getAppColumns().stream().filter(AppColumn::isPrimaryKey).map(AppColumn::getName).forEach(primary::add);
            indexes.add(primary);
            for (var index : table.getAppIndexes()) indexes.add(index.getPaths().stream()
                    .map(path -> appDdlIndexObjectPath(table, type, path))
                    .map(path -> path.startsWith(type + ".") ? RepositoryHydrationRule.objectIdPath(path) : path)
                    .toList());
        }
        var distinct = new HashSet<>(columns);
        var equalityColumns = new HashSet<>(columns.subList(0, equalities));
        if (distinct.size() == columns.size() && indexes.stream().anyMatch(index -> index.size() >= columns.size()
                && equalityColumns.equals(new HashSet<>(index.subList(0, equalities)))
                && index.subList(equalities, columns.size()).equals(columns.subList(equalities, columns.size())))) {
            return true;
        }
        boolean indexed = columns.stream().allMatch(column -> indexes.stream().anyMatch(index -> index.contains(column)));
        queryError(ctx, indexed ? "QUERY_RANGE_ORDER" : "QUERY_NOT_INDEXED",
                "Query columns must cover a leading key or index prefix with consecutive range or in columns: " + columns + ".");
        return false;
    }

    private static Op queryOperator(String operator) {
        return switch (operator) {
            case "==" -> Op.EQ;
            case ">" -> Op.GT;
            case ">=" -> Op.GE;
            case "<" -> Op.LT;
            case "<=" -> Op.LE;
            default -> throw new IllegalArgumentException(operator);
        };
    }

    private void queryError(ParserRuleContext ctx, String code, String message) {
        var token = ctx == null ? null : ctx.getStart();
        int line = token == null ? 1 : Math.max(1, token.getLine());
        int column = token == null ? 1 : Math.max(1, token.getCharPositionInLine() + 1);
        CompilerDiagnostics.error(code, getAntlrFile(), line, column, message, "Check the APP declaration and SPP signature.");
        String diagnostic = getAntlrFile() + ":" + line + ":" + column + " [" + code + "] " + message;
        getSppDomian().addAppParseError(diagnostic);
        getLogger().error(diagnostic);
    }

    @Override default void enterRepositoryKeyInterception(AppParser.RepositoryKeyInterceptionContext ctx) { }
    @Override default void exitRepositoryKeyInterception(AppParser.RepositoryKeyInterceptionContext ctx) { }
    @Override default void enterRepositoryKeyRewrite(AppParser.RepositoryKeyRewriteContext ctx) { }
    @Override default void exitRepositoryKeyRewrite(AppParser.RepositoryKeyRewriteContext ctx) { }
    @Override default void enterRepositoryKeyTerm(AppParser.RepositoryKeyTermContext ctx) { }
    @Override default void exitRepositoryKeyTerm(AppParser.RepositoryKeyTermContext ctx) { }

    private Map<String, List<KeyTerm>> repositoryKeyRewrites(AppParser.RepositoryKeyInterceptionContext ctx,
                                                             RepositoryHydrationRule rule) {
        Map<String, List<KeyTerm>> rewrites = new LinkedHashMap<>();
        for (var assignment : ctx.repositoryKeyRewrite()) {
            String path = assignment.qualifiedName().getText();
            validateTextRepositoryKey(assignment, rule, path);
            List<KeyTerm> expression = new ArrayList<>();
            for (var term : assignment.repositoryKeyTerm()) {
                boolean literal = term.StringLiteral() != null;
                String text = term.getText();
                if (!literal) validateTextRepositoryKey(term, rule, text);
                expression.add(new KeyTerm(text, literal));
            }
            if (rewrites.putIfAbsent(path, List.copyOf(expression)) != null) {
                logSppError(assignment, "Duplicate intercepted repository key " + path + ".");
            }
        }
        return rewrites;
    }

    private void validateTextRepositoryKey(ParserRuleContext ctx, RepositoryHydrationRule rule, String path) {
        var keys = rule.keyTargets().stream().filter(key -> key.getRepositoryObjectIdPath().equals(path)).toList();
        if (keys.size() != 1) {
            logSppError(ctx, "Repository key interception requires a unique declared key: " + path + ".");
            return;
        }
        KeyTarget key = keys.get(0);
        var object = getSppDomian().getSppClass(key.getObjectType());
        if (key.isPlatform() || key.isSingleton() || key.op() != Op.EQ
                || !(object instanceof SppClass objectClass) || !isTextRepositoryField(objectClass, key.getObjectIdPath())) {
            logSppError(ctx, "Repository key interception requires a String key: " + path + ".");
        }
    }

    private static boolean isTextRepositoryField(SppClass object, String path) {
        String[] member = path.split("\\.", 2);
        SppField field = object.getField(member[0]);
        if (field == null || field.getArrayDimension() != 0 || field.getType() == null) return false;
        return member.length == 1 ? "String".equals(field.getType().getName())
                : field.getType() instanceof SppClass nested && isTextRepositoryField(nested, member[1]);
    }

    @Override
    default void enterBusinessIdempotencyModifier(AppParser.BusinessIdempotencyModifierContext ctx) {
        getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems()).declareBusinessIdempotency();
    }
    @Override default void exitBusinessIdempotencyModifier(AppParser.BusinessIdempotencyModifierContext ctx) { }

    @Override
    default void enterOptionalRepositoryModifier(AppParser.OptionalRepositoryModifierContext ctx) {
        getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems()).declareOptionalRepository();
    }
    @Override default void exitOptionalRepositoryModifier(AppParser.OptionalRepositoryModifierContext ctx) { }

    @Override
    default void enterPersistWriteModifier(AppParser.PersistWriteModifierContext ctx) {
        ScopeItem item = getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems());
        List<KeyTarget> keys = new ArrayList<>();
        for (var column : ctx.keyColumns) keys.add(new KeyTarget(-1, ctx.persistTarget.getText() + "." + column.getText()));
        item.getPersistenceRules().add(new com.servpp.lang.models.app.PersistenceRule(
                ctx.persistenceOperation().getText(), keys));
    }
    @Override default void exitPersistWriteModifier(AppParser.PersistWriteModifierContext ctx) { }
    @Override default void enterPersistKeysWord(AppParser.PersistKeysWordContext ctx) { }
    @Override default void exitPersistKeysWord(AppParser.PersistKeysWordContext ctx) { }
    @Override default void enterPersistenceOperation(AppParser.PersistenceOperationContext ctx) { }
    @Override default void exitPersistenceOperation(AppParser.PersistenceOperationContext ctx) { }

    @Override default void enterDeclaredIdempotencyModifier(AppParser.DeclaredIdempotencyModifierContext ctx) {
        ScopeItem item = getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems());
        var keys = ctx.keyPaths.stream().map(org.antlr.v4.runtime.ParserRuleContext::getText).toList();
        var facts = ctx.factPaths.stream().map(org.antlr.v4.runtime.ParserRuleContext::getText).toList();
        item.setDeclaredIdempotency(keys, facts);
        item.setOrderKey("idempotency".equals(ctx.getStart().getText()));
        if (ctx.requestDuration() != null) {
            try {
                item.setDuplicateWindow(RequestDuration.value(ctx.requestDuration()));
            } catch (RuntimeException failure) { logSppError(ctx, "Duplicate guard window requires a positive duration with a supported unit (or a legacy positive ISO-8601 duration): " + ctx.requestDuration().getText()); }
        }
    }
    @Override default void exitDeclaredIdempotencyModifier(AppParser.DeclaredIdempotencyModifierContext ctx) { }

    @Override
    default void enterPersistenceVersionModifier(AppParser.PersistenceVersionModifierContext ctx) {
        ScopeItem item = getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems());
        KeyTarget expected = persistenceTarget(ctx.qualifiedName(0));
        KeyTarget proposed = ctx.qualifiedName().size() == 1 ? expected : persistenceTarget(ctx.qualifiedName(1));
        item.getPersistenceVersions().add(new com.servpp.lang.models.app.PersistenceVersion(expected, proposed, ctx.advance != null));
    }

    @Override default void exitPersistenceVersionModifier(AppParser.PersistenceVersionModifierContext ctx) { }

    @Override
    default void enterBusinessNumberModifier(AppParser.BusinessNumberModifierContext ctx) {
        ScopeItem item = getLastElement(getLastElement(getCurrentRuleBlock().getAppScope().getScopelist()).getScopeItems());
        String literal = ctx.StringLiteral().getText();
        item.getBusinessNumbers().add(new ScopeItem.BusinessNumber(persistenceTarget(ctx.qualifiedName()), literal.substring(1,literal.length()-1)));
    }

    private KeyTarget persistenceTarget(AppParser.QualifiedNameContext name) {
        return new KeyTarget(-1, name.getText());
    }

    @Override
    default void enterRepositoryByTypeModifier(AppParser.RepositoryByTypeModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        String objectType = ctx.Identifier().getText();
        List<KeyTarget> targets = repositoryTargetsFromAppDdl(ctx, objectType);
        if (!targets.isEmpty()) {
            RepositoryHydrationRule rule = new RepositoryHydrationRule(
                    objectType,
                    targets,
                    NameUtil.firstToLowerCase(objectType, true),
                    ctx.repositoryUsing() == null ? null : ctx.repositoryUsing().Identifier().getText(),
                    true,
                    repositoryPrimaryKeySourceHint(objectType, targets));
            scopeItem.addRepositoryHydrationRule(rule);
            validateRepositoryKeyObjectTypes(ctx, rule);
        }
    }

    @Override
    default void exitRepositoryByTypeModifier(AppParser.RepositoryByTypeModifierContext ctx) {
    }

    @Override
    default void enterRepositoryByForeignTypeModifier(AppParser.RepositoryByForeignTypeModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        String objectType = ctx.Identifier(0).getText();
        String foreignType = ctx.Identifier(1).getText();
        List<KeyTarget> targets = repositoryTargetsFromAppDdlForeignKey(ctx, objectType, foreignType);
        if (!targets.isEmpty()) {
            RepositoryHydrationRule rule = new RepositoryHydrationRule(
                    objectType,
                    targets,
                    NameUtil.firstToLowerCase(objectType, true),
                    ctx.repositoryUsing() == null ? null : ctx.repositoryUsing().Identifier().getText(),
                    true,
                    repositoryForeignTypeSourceHint(objectType, targets));
            scopeItem.addRepositoryHydrationRule(rule);
        }
    }

    @Override
    default void exitRepositoryByForeignTypeModifier(AppParser.RepositoryByForeignTypeModifierContext ctx) {
    }

    @Override
    default void enterRepositoryByIndexModifier(AppParser.RepositoryByIndexModifierContext ctx) {
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        String objectType = ctx.Identifier(0).getText();
        String indexName = ctx.Identifier(1).getText();
        List<KeyTarget> targets = repositoryTargetsFromAppDdlIndex(ctx, objectType, indexName);
        if (!targets.isEmpty()) {
            RepositoryHydrationRule rule = new RepositoryHydrationRule(
                    objectType,
                    targets,
                    NameUtil.firstToLowerCase(objectType, true),
                    ctx.repositoryUsing() == null ? null : ctx.repositoryUsing().Identifier().getText(),
                    true,
                    repositoryIndexSourceHint(objectType, targets));
            scopeItem.addRepositoryHydrationRule(rule);
            validateRepositoryKeyObjectTypes(ctx, rule);
        }
    }

    @Override
    default void exitRepositoryByIndexModifier(AppParser.RepositoryByIndexModifierContext ctx) {
    }

    @Override
    default void enterRepositoryUsing(AppParser.RepositoryUsingContext ctx) {
    }

    @Override
    default void exitRepositoryUsing(AppParser.RepositoryUsingContext ctx) {
    }

    @Override
    default void enterSnapshotUsing(AppParser.SnapshotUsingContext ctx) {
    }

    @Override
    default void exitSnapshotUsing(AppParser.SnapshotUsingContext ctx) {
    }

    @Override
    default void exitBusinessNumberModifier(AppParser.BusinessNumberModifierContext ctx) {}

    @Override
    default void enterScopeItemIdentifier(AppParser.ScopeItemIdentifierContext ctx){
        String clsName = ctx.getChild(0).getText();
        RuleBlock ruleBlock = getCurrentRuleBlock();
        ScopeDefine scopeDefine = getLastElement(ruleBlock.getAppScope().getScopelist());
        ScopeItem scopeItem = getLastElement(scopeDefine.getScopeItems());
        scopeItem.setDeclaredServiceName(clsName);
        if("_default".equals(clsName)){
            List<SppService> defaultServices = new ArrayList<>();
            for(SppCompilationUnit sppClass:getSppDomian().getMapsOfClass().values()){
                if(sppClass instanceof SppService service && service.getScopeItem() != null){
                    ScopeItem theItem = service.getScopeItem();
                    if(theItem.isLocal() &&
                            theItem.getScopeDefine().getIn() == null &&
                            theItem.getScopeDefine().getOut() == null){//default entity services
                        defaultServices.add(service);
                    }
                }
            }
            for (int i = 0; i < defaultServices.size(); i++) {
                SppService defaultService = defaultServices.get(i);
                if (i == 0) {
                    scopeItem.setService(defaultService);
                } else {
                    scopeDefine.addScopeItem(scopeItem.copyForService(defaultService));
                }
            }
        }else {
            getSppDomian().resolveImplicitCrudService(clsName);
            SppCompilationUnit sppClass = getSppDomian().getSppClass(NameUtil.firstToLowerCase(clsName, false));
            if (sppClass instanceof SppService) {
                scopeItem.setService((SppService) sppClass);
                if (scopeItem.getTransactionType() == IConstance.TransactionType.quantum) {
                    ((SppService) sppClass).setQuantumService(true);
                }
                resolveNamedTargets(ctx, scopeItem);
                expandInferredSnapshotRules(ctx, scopeItem);
                validateArgumentSnapshotRules(ctx, scopeItem);
                normalizeRepositoryArgumentRules(ctx, scopeItem);
                validateArgumentRepositoryRules(ctx, scopeItem);
            } else {
                logSppError(ctx, clsName + " should be a service.");
            }
        }
    }

    default void expandInferredSnapshotRules(AppParser.ScopeItemIdentifierContext ctx, ScopeItem scopeItem) {
        if (scopeItem.getService() == null || scopeItem.getInferredObjectSnapshotRules().isEmpty()) {
            return;
        }
        int insertedRules = 0;
        for (InferredObjectSnapshotRule inferredRule : scopeItem.getInferredObjectSnapshotRules()) {
            List<SnapshotArgumentCandidate> argumentCandidates = argumentCandidatesForObjectType(
                    scopeItem.getService(), inferredRule.objectType());
            if (argumentCandidates.isEmpty()) {
                logSppError(ctx, "Snapshot " + inferredRule.objectType()
                        + " must match exactly one scalar service parameter or member on "
                        + scopeItem.getService().getName() + ".");
                continue;
            }
            if (argumentCandidates.size() > 1) {
                logSppError(ctx, "Snapshot " + inferredRule.objectType()
                        + " is ambiguous on service " + scopeItem.getService().getName()
                        + "; declare a named APP DDL index or use snapshot(argument(index, path))"
                        + " as a compatibility escape hatch.");
                continue;
            }
            SnapshotArgumentCandidate argumentCandidate = argumentCandidates.get(0);
            List<String> keyPaths = inferredRule.indexName() != null
                    ? snapshotPathsFromNamedAppDdlIndex(ctx, inferredRule.objectType(), inferredRule.indexName())
                    : inferredRule.referenceType() == null
                    ? snapshotPathsFromAppDdl(ctx, inferredRule.objectType())
                    : snapshotPathsFromAppDdlIndex(ctx, inferredRule.objectType(), inferredRule.referenceType());
            if (keyPaths.isEmpty()) {
                continue;
            }
            ObjectSnapshotRule rule;
            if (keyPaths.size() == 1) {
                String objectIdPath = argumentCandidate.argumentObjectIdPath(
                        RepositoryHydrationRule.objectIdPath(keyPaths.get(0)));
                rule = new ObjectSnapshotRule(ObjectSnapshotRule.Source.argument,
                        argumentCandidate.argumentIndex(), inferredRule.objectType() + "." + objectIdPath,
                        List.of(objectIdPath), inferredRule.timing(),
                        inferredRule.repositoryName(), true);
            } else {
                if (inferredRule.indexName() == null && inferredRule.referenceType() != null) {
                    logSppError(ctx, "Snapshot " + inferredRule.objectType() + " by "
                            + inferredRule.referenceType()
                            + " APP DDL index must resolve to exactly one object id path; use "
                            + "snapshot(" + inferredRule.objectType()
                            + " by index <name>) or snapshot(argument(index, path)) as a compatibility"
                            + " escape hatch for ambiguous indexes.");
                    continue;
                }
                List<String> objectIdPaths = keyPaths.stream()
                        .map(RepositoryHydrationRule::objectIdPath)
                        .map(argumentCandidate::argumentObjectIdPath)
                        .toList();
                rule = new ObjectSnapshotRule(ObjectSnapshotRule.Source.argument,
                        argumentCandidate.argumentIndex(), inferredRule.objectType() + "." + objectIdPaths.get(0),
                        objectIdPaths, inferredRule.timing(), inferredRule.repositoryName(), true);
            }
            int insertionIndex = inferredRule.insertionIndex() < 0
                    ? scopeItem.getObjectSnapshotRules().size()
                    : Math.min(inferredRule.insertionIndex() + insertedRules,
                    scopeItem.getObjectSnapshotRules().size());
            scopeItem.getObjectSnapshotRules().add(insertionIndex, rule);
            insertedRules++;
            validateSnapshotObjectPath(ctx, scopeItem.getService(), rule);
        }
    }

    default List<Integer> argumentIndexesForObjectType(SppService service, String objectType) {
        List<Integer> indexes = new ArrayList<>();
        List<SppLocalVar> arguments = service.getServiceBody().getSppLocalVarList();
        for (int i = 0; i < arguments.size(); i++) {
            SppLocalVar argument = arguments.get(i);
            if (argument.getType() != null
                    && objectType.equals(argument.getType().getName())
                    && argument.getArrayDimension() == 0) {
                indexes.add(i);
            }
        }
        return indexes;
    }

    default List<SnapshotArgumentCandidate> argumentCandidatesForObjectType(SppService service, String objectType) {
        List<SnapshotArgumentCandidate> directCandidates = new ArrayList<>();
        List<SnapshotArgumentCandidate> memberCandidates = new ArrayList<>();
        List<SppLocalVar> arguments = service.getServiceBody().getSppLocalVarList();
        for (int i = 0; i < arguments.size(); i++) {
            SppLocalVar argument = arguments.get(i);
            if (argument.getType() == null || argument.getArrayDimension() != 0) {
                continue;
            }
            if (objectType.equals(argument.getType().getName())) {
                directCandidates.add(new SnapshotArgumentCandidate(i, ""));
                continue;
            }
            if (argument.getType() instanceof SppClass argumentClass) {
                for (String memberPath : memberPathsForObjectType(argumentClass, objectType, new HashSet<>())) {
                    memberCandidates.add(new SnapshotArgumentCandidate(i, memberPath));
                }
            }
        }
        return directCandidates.isEmpty() ? memberCandidates : directCandidates;
    }

    default List<String> memberPathsForObjectType(SppClass rootClass, String objectType, Set<String> visitingTypes) {
        if (rootClass == null || !visitingTypes.add(rootClass.getName())) {
            return List.of();
        }
        List<String> paths = new ArrayList<>();
        for (SppField field : rootClass.getSppFieldList()) {
            if (field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass fieldClass)) {
                continue;
            }
            if (objectType.equals(fieldClass.getName())) {
                paths.add(field.getName());
                continue;
            }
            for (String nestedPath : memberPathsForObjectType(fieldClass, objectType, visitingTypes)) {
                paths.add(field.getName() + "." + nestedPath);
            }
        }
        visitingTypes.remove(rootClass.getName());
        return paths;
    }

    record SnapshotArgumentCandidate(int argumentIndex, String memberPath) {
        String argumentObjectIdPath(String objectIdPath) {
            if (memberPath == null || memberPath.isBlank()) {
                return objectIdPath;
            }
            return memberPath + "." + objectIdPath;
        }
    }

    default void normalizeRepositoryArgumentRules(AppParser.ScopeItemIdentifierContext ctx, ScopeItem scopeItem) {
        if (scopeItem.getService() == null || scopeItem.getRepositoryHydrationRules().isEmpty()) {
            return;
        }
        List<RepositoryHydrationRule> rules = scopeItem.getRepositoryHydrationRules();
        for (int i = 0; i < rules.size(); i++) {
            RepositoryHydrationRule rule = rules.get(i);
            if (rule.queryForm()) continue;
            String responseMethodName = inferRepositoryResponseMethodName(ctx, scopeItem.getService(), rule);
            List<KeyTarget> normalizedTargets = new ArrayList<>();
            boolean changed = false;
            for (KeyTarget target : rule.keyTargets()) {
                KeyTarget normalized = normalizeRepositoryArgumentTarget(ctx, scopeItem.getService(), rule, target);
                normalizedTargets.add(normalized);
                changed = changed || !normalized.equals(target);
            }
            changed = changed || !responseMethodName.equals(rule.responseMethodName());
            if (changed) {
                rules.set(i, new RepositoryHydrationRule(rule.objectType(), normalizedTargets,
                        responseMethodName, rule.repositoryName(), rule.appDdlInferred(), rule.sourceHint(),
                        rule.keyRewrites()));
            }
        }
    }

    default String inferRepositoryResponseMethodName(AppParser.ScopeItemIdentifierContext ctx,
                                                    SppService service, RepositoryHydrationRule rule) {
        if (!rule.appDdlInferred()) {
            String destination = rule.responseMethodName();
            if (service.getServiceBody().getQualifieField(destination) != null) return destination;
            int dot = destination.indexOf('.');
            String root = dot < 0 ? destination : destination.substring(0, dot);
            String suffix = dot < 0 ? "" : destination.substring(dot);
            return service.getServiceBody().getSppLocalVarList().stream()
                    .filter(parameter -> parameter.getParticipantWireName().equals(root))
                    .map(parameter -> parameter.getName() + suffix)
                    .findFirst().orElse(destination);
        }
        var stored = getSppDomian().getSppClass(rule.getObjectType());
        var candidates = service.getServiceBody().getSppLocalVarList().stream()
                .filter(parameter -> parameter.getType() == stored
                        || parameter.getType() instanceof SppClass role && stored instanceof SppClass player
                        && com.servpp.lang.models.SharedPlayerBinding.player(getSppDomian(), role) == player
                        && com.servpp.lang.models.SharedPlayerBinding.resolve(getSppDomian(), player, role) != null)
                .toList();
        var collections = candidates.stream().filter(parameter -> parameter.getArrayDimension() == 1).toList();
        if (!collections.isEmpty()) candidates = collections;
        if (candidates.size() == 1) return candidates.getFirst().getName();
        if (candidates.size() > 1) {
            if (!collections.isEmpty()) {
                logSppError(ctx, "Repository result collection is ambiguous on service " + service.getFuncName()
                        + " for " + rule.getObjectType() + "; name the destination explicitly.");
            } else if (candidates.stream().anyMatch(parameter -> parameter.getName().equals(rule.responseMethodName()))) {
                return rule.responseMethodName();
            }
        }
        return rule.responseMethodName();
    }

    default boolean hasRepositoryResponseField(SppService service, String responseMethodName) {
        if (service == null || responseMethodName == null) {
            return false;
        }
        for (SppLocalVar returnValue : service.getReturns().getSppLocalVarList()) {
            if (responseMethodName.equals(returnValue.getName())) {
                return true;
            }
        }
        return false;
    }

    default KeyTarget normalizeRepositoryArgumentTarget(AppParser.ScopeItemIdentifierContext ctx,
                                                       SppService service,
                                                       RepositoryHydrationRule rule,
                                                       KeyTarget target) {
        if (matchesRepositoryArgument(service, target.argumentIndex(), target.objectPath())) {
            return target;
        }
        if (!isRepositoryAppDdlIndexPath(rule.getObjectType(), target.repositoryObjectPath())) {
            return target;
        }
        List<KeyTarget> candidates = new ArrayList<>();
        List<SppLocalVar> arguments = service.getServiceBody().getSppLocalVarList();
        for (int i = 0; i < arguments.size(); i++) {
            SppLocalVar argument = arguments.get(i);
            if (argument.getType() == null || argument.getArrayDimension() != 0) {
                continue;
            }
            String argumentType = argument.getType().getName();
            if (argument.getType() instanceof SppClass role
                    && getSppDomian().getSppClass(target.getObjectType()) instanceof SppClass player
                    && com.servpp.lang.models.SharedPlayerBinding.player(getSppDomian(), role) == player) {
                var binding = com.servpp.lang.models.SharedPlayerBinding.resolve(getSppDomian(), role, player);
                if (binding != null) {
                    String path = com.servpp.lang.models.SharedPlayerBinding.sourcePath(binding.fields(), target.getObjectIdPath());
                    if (path != null && hasFieldPath(role, path))
                        candidates.add(new KeyTarget(i, argumentType + "." + path, target.repositoryObjectPath()));
                }
            }
            if (argumentType.equals(target.getObjectType())
                    && argument.getType() instanceof SppClass argumentClass
                    && hasFieldPath(argumentClass, target.getObjectIdPath())) {
                candidates.add(new KeyTarget(i, target.objectPath(), target.repositoryObjectPath()));
            }
            if (argumentType.equals(RepositoryHydrationRule.objectType(target.repositoryObjectPath()))
                    && argument.getType() instanceof SppClass argumentClass
                    && hasFieldPath(argumentClass, RepositoryHydrationRule.objectIdPath(target.repositoryObjectPath()))) {
                candidates.add(new KeyTarget(i, target.repositoryObjectPath(), target.repositoryObjectPath()));
            }
            String relativePath = relativeRepositoryArgumentPath(target.repositoryObjectPath(), argumentType);
            if (relativePath != null) {
                candidates.add(new KeyTarget(i, argumentType + "." + relativePath, target.repositoryObjectPath()));
            }
            if (target.getObjectType().equals(rule.getObjectType())) {
                KeyTarget appDdlPrimaryKeyTarget = repositoryArgumentTargetFromAppDdlPrimaryKey(argumentType,
                        rule.getObjectType(), target.repositoryObjectPath(), i);
                if (appDdlPrimaryKeyTarget != null) {
                    candidates.add(appDdlPrimaryKeyTarget);
                }
            }
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        if (candidates.size() > 1) {
            logSppError(ctx, "Repository rule for target " + rule.responseMethodName()
                    + " is ambiguous on service " + service.getName()
                    + "; declare a named APP DDL index or use repository(argument(...), ...)"
                    + " as a compatibility escape hatch.");
        }
        return target;
    }

    default KeyTarget repositoryArgumentTargetFromAppDdlPrimaryKey(String argumentType,
                                                                  String repositoryObjectType,
                                                                  String repositoryObjectPath,
                                                                  int argumentIndex) {
        String repositoryPlatformColumn = RepositoryHydrationRule.objectIdPath(repositoryObjectPath);
        if (argumentType == null || repositoryObjectType == null || repositoryObjectPath == null
                || repositoryPlatformColumn == null || repositoryPlatformColumn.isBlank()
                || repositoryPlatformColumn.contains(".")) {
            return null;
        }
        AppTable argumentTable = findAppTableByBusinessType(argumentType);
        if (argumentTable == null) {
            return null;
        }
        List<String> matchingPrimaryKeyPaths = new ArrayList<>();
        for (String primaryKeyPath : appDdlPrimaryKeyPaths(null, argumentTable, argumentType,
                new HashSet<>(), "Repository")) {
            String primaryKeyObjectPath = RepositoryHydrationRule.objectIdPath(primaryKeyPath);
            if (repositoryPlatformColumnMatchesObjectPath(repositoryPlatformColumn, primaryKeyObjectPath)) {
                matchingPrimaryKeyPaths.add(primaryKeyPath);
            }
        }
        if (matchingPrimaryKeyPaths.size() != 1) {
            return null;
        }
        return new KeyTarget(argumentIndex, matchingPrimaryKeyPaths.get(0), repositoryObjectPath);
    }

    default boolean repositoryPlatformColumnMatchesObjectPath(String platformColumn, String objectPath) {
        if (platformColumn == null || objectPath == null || objectPath.isBlank()) {
            return false;
        }
        String leafName = objectPath.contains(".")
                ? objectPath.substring(objectPath.lastIndexOf('.') + 1)
                : objectPath;
        return repositoryColumnCanonicalName(platformColumn).equals(repositoryColumnCanonicalName(leafName))
                || repositoryColumnCanonicalName(platformColumn).equals(repositoryColumnCanonicalName(objectPath));
    }

    default String repositoryColumnCanonicalName(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                builder.append(Character.toLowerCase(ch));
            }
        }
        return builder.toString();
    }

    default boolean isRepositoryAppDdlIndexPath(String objectType, String repositoryObjectPath) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            return false;
        }
        for (AppIndex appIndex : appTable.getAppIndexes()) {
            for (String indexPath : appIndex.getPaths()) {
                if (indexPath.equals(repositoryObjectPath)
                        || repositoryObjectPath.equals(appDdlIndexObjectPath(appTable, objectType, indexPath))) {
                    return true;
                }
            }
        }
        return appTable.getIndexes().contains(repositoryObjectPath);
    }

    default boolean matchesRepositoryArgument(SppService service, int argumentIndex, String objectPath) {
        if (argumentIndex < 0 || argumentIndex >= service.getServiceBody().getSppLocalVarList().size()) {
            return false;
        }
        SppLocalVar argument = service.getServiceBody().getLocalVar(argumentIndex);
        return argument.getType() != null
                && argument.getArrayDimension() == 0
                && argument.getType().getName().equals(RepositoryHydrationRule.objectType(objectPath));
    }

    default String relativeRepositoryArgumentPath(String repositoryObjectPath, String argumentType) {
        String objectType = RepositoryHydrationRule.objectType(repositoryObjectPath);
        SppCompilationUnit objectUnit = getSppDomian().getSppClass(objectType);
        if (!(objectUnit instanceof SppClass currentClass)) {
            return null;
        }
        String[] parts = RepositoryHydrationRule.objectIdPath(repositoryObjectPath).split("\\.");
        for (int i = 0; i < parts.length - 1; i++) {
            SppField field = currentClass.getField(parts[i]);
            if (field == null || !(field.getType() instanceof SppClass nestedClass)) {
                return null;
            }
            if (argumentType.equals(nestedClass.getName())) {
                String relativePath = String.join(".", java.util.Arrays.copyOfRange(parts, i + 1, parts.length));
                if (hasFieldPath(nestedClass, relativePath)) {
                    return relativePath;
                }
                return null;
            }
            currentClass = nestedClass;
        }
        return null;
    }

    default void validateArgumentRepositoryRules(AppParser.ScopeItemIdentifierContext ctx, ScopeItem scopeItem) {
        if (scopeItem.getService() == null) {
            return;
        }
        for (RepositoryHydrationRule rule : scopeItem.getRepositoryHydrationRules()) {
            if (rule.queryForm()) continue;
            for (KeyTarget target : rule.keyTargets()) {
                int argumentIndex = target.argumentIndex();
                SppService service = scopeItem.getService();
                if (argumentIndex < 0 || argumentIndex >= service.getServiceBody().getSppLocalVarList().size()) {
                    logSppError(ctx, "Repository argument index " + argumentIndex
                            + " is outside service " + service.getName() + " parameter list.");
                    continue;
                }
                SppLocalVar argument = service.getServiceBody().getLocalVar(argumentIndex);
                if (argument.getType() == null) {
                    logSppError(ctx, "Repository argument(" + argumentIndex + ", "
                            + target.objectPath() + ") object type must match service parameter type <unknown>.");
                    continue;
                }
                if (!repositoryArgumentMatchesParameter(argument, target)) {
                    logSppError(ctx, "Repository argument(" + argumentIndex + ", "
                            + target.objectPath() + ") object type must match service parameter type "
                            + argument.getType().getName() + ".");
                }
            }
        }
    }

    default boolean repositoryArgumentMatchesParameter(SppLocalVar argument, KeyTarget target) {
        if (argument == null || argument.getType() == null || target == null || argument.getArrayDimension() > 1) {
            return false;
        }
        String argumentType = argument.getType().getName();
        String objectType = target.getObjectType();
        return argumentType.equals(objectType)
                || argumentType.equals(RepositoryHydrationRule.objectType(target.repositoryObjectPath()))
                || roleTakesEntity(argumentType, objectType);
    }

    default void validateArgumentSnapshotRules(AppParser.ScopeItemIdentifierContext ctx, ScopeItem scopeItem) {
        if (scopeItem.getService() == null) {
            return;
        }
        for (ObjectSnapshotRule rule : scopeItem.getObjectSnapshotRules()) {
            if (rule.source() != ObjectSnapshotRule.Source.argument) {
                continue;
            }
            int argumentIndex = rule.argumentIndex();
            SppService service = scopeItem.getService();
            if (argumentIndex < 0 || argumentIndex >= service.getServiceBody().getSppLocalVarList().size()) {
                logSppError(ctx, "Snapshot argument index " + argumentIndex
                        + " is outside service " + service.getName() + " parameter list.");
                continue;
            }
            SppLocalVar argument = service.getServiceBody().getLocalVar(argumentIndex);
            if (argument.getType() == null) {
                logSppError(ctx, "Snapshot argument(" + argumentIndex + ", "
                        + rule.objectPath() + ") object type must match service parameter type <unknown>.");
                continue;
            }
            if (argument.getType().getName().equals(rule.getObjectType())) {
                continue;
            }
            if (rule.appDdlInferred() && argument.getArrayDimension() == 0
                    && argument.getType() instanceof SppClass argumentClass
                    && rule.objectIdPaths().stream().allMatch(path -> hasFieldPath(argumentClass, path))) {
                continue;
            }
            if (!argument.getType().getName().equals(rule.getObjectType())) {
                logSppError(ctx, "Snapshot argument(" + argumentIndex + ", "
                        + rule.objectPath() + ") object type must match service parameter type "
                        + argument.getType().getName() + ".");
            }
        }
    }

    default void validateSnapshotObjectPath(AppParser.SnapshotTargetContext ctx, ObjectSnapshotRule rule) {
        validateSnapshotObjectPath((org.antlr.v4.runtime.ParserRuleContext) ctx, rule);
    }

    default void validateSnapshotObjectPath(org.antlr.v4.runtime.ParserRuleContext ctx, ObjectSnapshotRule rule) {
        SppCompilationUnit objectType = getSppDomian().getSppClass(rule.getObjectType());
        if (!(objectType instanceof SppClass objectClass)) {
            logSppError(ctx, "Snapshot object type " + rule.getObjectType() + " not defined.");
            return;
        }
        for (String objectIdPath : rule.objectIdPaths()) {
            String objectPath = rule.getObjectType() + "." + objectIdPath;
            if (objectIdPath.isBlank()) {
                logSppError(ctx, "Snapshot " + rule.objectPath()
                        + " must include an object id field path.");
                continue;
            }
            if (!hasFieldPath(objectClass, objectIdPath)) {
                if (isAppDdlPlatformSnapshotPath(rule.getObjectType(), objectIdPath)
                        || isRoleTakeSnapshotPath(rule.getObjectType(), objectIdPath)) {
                    continue;
                }
                logSppError(ctx, "Snapshot object id path " + objectPath
                        + " not found.");
            }
        }
    }

    default void validateSnapshotObjectPath(org.antlr.v4.runtime.ParserRuleContext ctx,
                                            SppService service,
                                            ObjectSnapshotRule rule) {
        if (service == null || rule.source() != ObjectSnapshotRule.Source.argument
                || rule.argumentIndex() < 0
                || rule.argumentIndex() >= service.getServiceBody().getSppLocalVarList().size()) {
            validateSnapshotObjectPath(ctx, rule);
            return;
        }
        SppLocalVar argument = service.getServiceBody().getLocalVar(rule.argumentIndex());
        if (argument.getType() == null || argument.getArrayDimension() != 0
                || rule.getObjectType().equals(argument.getType().getName())) {
            validateSnapshotObjectPath(ctx, rule);
            return;
        }
        SppCompilationUnit snapshotObjectType = getSppDomian().getSppClass(rule.getObjectType());
        if (!(snapshotObjectType instanceof SppClass)) {
            logSppError(ctx, "Snapshot object type " + rule.getObjectType() + " not defined.");
            return;
        }
        if (!(argument.getType() instanceof SppClass argumentClass)) {
            validateSnapshotObjectPath(ctx, rule);
            return;
        }
        for (String objectIdPath : rule.objectIdPaths()) {
            String objectPath = argument.getType().getName() + "." + objectIdPath;
            if (objectIdPath.isBlank()) {
                logSppError(ctx, "Snapshot " + rule.objectPath()
                        + " must include an object id field path.");
                continue;
            }
            if (!hasFieldPath(argumentClass, objectIdPath)) {
                if (isAppDdlPlatformSnapshotPath(rule.getObjectType(), objectIdPath)
                        || isRoleTakeSnapshotPath(rule.getObjectType(), objectIdPath)) {
                    continue;
                }
                logSppError(ctx, "Snapshot object id path " + objectPath
                        + " not found.");
            }
        }
    }

    default boolean isAppDdlPlatformSnapshotPath(String objectType, String objectIdPath) {
        if (objectType == null || objectIdPath == null || objectIdPath.isBlank() || objectIdPath.contains(".")) {
            return false;
        }
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            return false;
        }
        return appTable.getAppColumns().stream()
                .anyMatch(column -> objectIdPath.equals(column.getName()) && !column.isObjectBacked());
    }

    default boolean isRoleTakeSnapshotPath(String objectType, String objectIdPath) {
        if (objectType == null || objectIdPath == null || objectIdPath.isBlank()) {
            return false;
        }
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            return false;
        }
        List<RoleTakeKeyTarget> targets = roleTakeKeyTargets(objectType, platformPrimaryKeys(appTable));
        for (RoleTakeKeyTarget target : targets) {
            String roleTakePath = roleTakeRepositoryObjectPath(target);
            if (objectIdPath.equals(roleTakePath)
                    || objectIdPath.equals(RepositoryHydrationRule.objectIdPath(roleTakePath))
                    || objectIdPath.equals(RepositoryHydrationRule.objectIdPath(target.argumentPath()))) {
                return true;
            }
        }
        return false;
    }

    default void validateRepositoryObjectPath(org.antlr.v4.runtime.ParserRuleContext ctx, KeyTarget target) {
        SppCompilationUnit objectType = getSppDomian().getSppClass(target.getObjectType());
        if (!(objectType instanceof SppClass objectClass)) {
            logSppError(ctx, "Repository object type " + target.getObjectType() + " not defined.");
            return;
        }
        if (target.getObjectIdPath().isBlank()) {
            logSppError(ctx, "Repository " + target.objectPath()
                    + " must include an object id field path.");
            return;
        }
        if (com.servpp.lang.models.ParticipantRoleBindings.isStorageIdentityPath(getSppDomian(),objectClass,target.getObjectIdPath())) return;
        if (!hasFieldPath(objectClass, target.getObjectIdPath())) {
            if (isAppDdlPlatformRepositoryTarget(target)) {
                return;
            }
            logSppError(ctx, "Repository object id path " + target.objectPath()
                    + " not found.");
        }
    }

    default boolean isAppDdlPlatformRepositoryTarget(KeyTarget target) {
        AppTable appTable = findAppTableByBusinessType(target.getObjectType());
        if (appTable == null) {
            return false;
        }
        String repositoryPath = target.getRepositoryObjectIdPath();
        if (repositoryPath == null || repositoryPath.isBlank() || repositoryPath.contains(".")) {
            return false;
        }
        return appTable.getAppColumns().stream()
                .anyMatch(column -> repositoryPath.equals(column.getName()) && !column.isObjectBacked());
    }

    default void validateRepositoryKeyObjectTypes(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                  RepositoryHydrationRule rule) {
        if (rule.keyTargets().isEmpty()) {
            return;
        }
        String objectType = rule.getObjectType();
        for (KeyTarget target : rule.keyTargets()) {
            String repositoryObjectType = RepositoryHydrationRule.objectType(target.repositoryObjectPath());
            if (!objectType.equals(repositoryObjectType)) {
                logSppError(ctx, "Repository rule for target " + rule.responseMethodName()
                        + " must use one object type, but found " + objectType
                        + " and " + repositoryObjectType + ".");
            }
        }
    }

    default List<KeyTarget> repositoryTargetsFromAppDdl(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                        String objectType) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            logSppError(ctx, "Repository " + objectType
                    + " must map to an APP DDL table with primary keys.");
            return List.of();
        }
        List<KeyTarget> roleTakePrimaryKeyTargets = repositoryTargetsFromRoleTakePrimaryKeys(ctx, appTable,
                objectType);
        if (!roleTakePrimaryKeyTargets.isEmpty()) {
            return roleTakePrimaryKeyTargets;
        }
        List<String> keyPaths = appDdlPrimaryKeyPaths(ctx, appTable, objectType, new HashSet<>(), "Repository");
        List<KeyTarget> targets = new ArrayList<>();
        for (String keyPath : keyPaths) {
            targets.add(new KeyTarget(0, repositoryIdentityObjectPath(keyPath),keyPath));
            validateRepositoryObjectPath(ctx, targets.get(targets.size() - 1));
        }
        if (targets.isEmpty()) {
            logSppError(ctx, "Repository " + objectType
                    + " must map to APP DDL primary keys that can be read from argument(0).");
        }
        return targets;
    }

    default String repositoryIdentityObjectPath(String path) {
        String[] parts=path.split("\\.");
        var root=getSppDomian().getSppClass(parts[0]);
        if (!(root instanceof SppClass current)) return path;
        for(int i=1;i<parts.length;i++) {
            var field=current.getField(parts[i]);
            if(field==null && i==parts.length-1) {
                var table=findAppTableByBusinessType(current.getName());
                if(table!=null && table.isIndependentIdentity() && platformPrimaryKeys(table).equals(List.of(parts[i]))) {
                    parts[i]="@storageIdentity";return String.join(".",parts);
                }
            }
            if(field==null || field.getArrayDimension()!=0 || !(field.getType() instanceof SppClass nested)) return path;
            current=nested;
        }
        return path;
    }

    default List<KeyTarget> repositoryTargetsFromRoleTakePrimaryKeys(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                                     AppTable appTable,
                                                                     String objectType) {
        if (appTable.isIndependentIdentity()) return List.of();
        List<String> platformPrimaryKeys = platformPrimaryKeys(appTable);
        if (platformPrimaryKeys.isEmpty()) {
            return List.of();
        }
        List<RoleTakeKeyTarget> roleTakeKeys = roleTakeKeyTargets(objectType, platformPrimaryKeys);
        if (roleTakeKeys.isEmpty()) {
            return List.of();
        }
        if (roleTakeKeys.size() != platformPrimaryKeys.size()) {
            logSppError(ctx, "Repository " + objectType
                    + " has APP DDL platform primary keys that only partially match take(...) performers.");
            return List.of();
        }
        List<KeyTarget> targets = new ArrayList<>();
        for (RoleTakeKeyTarget roleTakeKey : roleTakeKeys) {
            KeyTarget target = new KeyTarget(0, roleTakeRepositoryObjectPath(roleTakeKey),
                    objectType + "." + roleTakeKey.platformColumn());
            validateRepositoryObjectPath(ctx, target);
            targets.add(target);
        }
        return targets;
    }

    default String repositoryPrimaryKeySourceHint(String objectType, List<KeyTarget> targets) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null || targets == null || targets.isEmpty()) {
            return null;
        }
        List<String> platformPrimaryKeys = platformPrimaryKeys(appTable);
        if (platformPrimaryKeys.isEmpty() || platformPrimaryKeys.size() != targets.size()) {
            return null;
        }
        List<RoleTakeKeyTarget> roleTakeKeys = roleTakeKeyTargets(objectType, platformPrimaryKeys);
        if (roleTakeKeys.size() != platformPrimaryKeys.size()) {
            return repositoryPrimaryKeyTargetsMatch(objectType, platformPrimaryKeys, targets)
                    ? "APP_DDL_PRIMARY_KEY"
                    : null;
        }
        for (int i = 0; i < targets.size(); i++) {
            KeyTarget target = targets.get(i);
            String roleTakePath = roleTakeRepositoryObjectPath(roleTakeKeys.get(i));
            String platformPath = objectType + "." + platformPrimaryKeys.get(i);
            if (!roleTakePath.equals(target.objectPath()) || !platformPath.equals(target.repositoryObjectPath())) {
                return repositoryPrimaryKeyTargetsMatch(objectType, platformPrimaryKeys, targets)
                        ? "APP_DDL_PRIMARY_KEY"
                        : null;
            }
        }
        return "APP_DDL_ROLE_TAKE_PRIMARY_KEY";
    }

    default String roleTakeRepositoryObjectPath(RoleTakeKeyTarget roleTakeKey) {
        return roleTakeKey.performerType() + "."
                + RepositoryHydrationRule.objectIdPath(roleTakeKey.argumentPath());
    }

    default String repositoryForeignTypeSourceHint(String objectType, List<KeyTarget> targets) {
        if (targets == null || targets.isEmpty()) {
            return null;
        }
        return targets.stream().anyMatch(target -> !objectType.equals(target.getObjectType())
                        && repositoryTargetUsesPlatformColumn(target))
                ? "APP_DDL_ROLE_TAKE"
                : "APP_DDL_FOREIGN_KEY";
    }

    default String repositoryIndexSourceHint(String objectType, List<KeyTarget> targets) {
        if (targets == null || targets.isEmpty()) {
            return null;
        }
        return targets.stream().anyMatch(target -> !objectType.equals(target.getObjectType())
                        && repositoryTargetUsesPlatformColumn(target))
                ? "APP_DDL_ROLE_TAKE"
                : "APP_DDL_NAMED_INDEX";
    }

    default boolean repositoryTargetUsesPlatformColumn(KeyTarget target) {
        String repositoryPath = RepositoryHydrationRule.objectIdPath(target.repositoryObjectPath());
        return repositoryPath != null && !repositoryPath.contains(".");
    }

    default boolean repositoryPrimaryKeyTargetsMatch(String objectType, List<String> platformPrimaryKeys,
                                                     List<KeyTarget> targets) {
        if (platformPrimaryKeys == null || targets == null || platformPrimaryKeys.size() != targets.size()) {
            return false;
        }
        for (int i = 0; i < targets.size(); i++) {
            KeyTarget target = targets.get(i);
            String platformPath = objectType + "." + platformPrimaryKeys.get(i);
            if (!platformPath.equals(target.objectPath()) || !platformPath.equals(target.repositoryObjectPath())) {
                return false;
            }
        }
        return true;
    }

    default List<String> platformPrimaryKeys(AppTable appTable) {
        if (appTable == null) {
            return List.of();
        }
        return appTable.getAppColumns().stream()
                .filter(AppColumn::isPrimaryKey)
                .filter(column -> !column.isObjectBacked())
                .map(AppColumn::getName)
                .filter(name -> name != null && !name.isBlank())
                .toList();
    }

    default List<KeyTarget> repositoryTargetsFromAppDdlForeignKey(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                                  String objectType,
                                                                  String foreignType) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            logSppError(ctx, "Repository " + objectType
                    + " must map to an APP DDL table with foreign keys.");
            return List.of();
        }
        List<String> indexPaths = repositoryIndexPathsForType(appTable, objectType, foreignType);
        if (indexPaths.size() == 1) {
            KeyTarget target = new KeyTarget(0, indexPaths.get(0));
            validateRepositoryObjectPath(ctx, target);
            return List.of(target);
        }
        if (indexPaths.size() > 1) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " is ambiguous across APP DDL indexes; use repository(" + objectType
                    + " by index <name>) or repository(argument(...), ...) as a compatibility"
                    + " escape hatch.");
            return List.of();
        }
        List<KeyTarget> roleTakeTargets = repositoryTargetsFromRoleTakeIndex(ctx, appTable, objectType, foreignType);
        if (!roleTakeTargets.isEmpty()) {
            return roleTakeTargets;
        }
        AppTable foreignTable = findAppTableByBusinessType(foreignType);
        List<SppField> foreignFields = repositoryForeignKeyFields(appTable, foreignType);
        if (foreignFields.isEmpty()) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " must match one APP DDL index or foreign key on " + appTable.getName() + ".");
            return List.of();
        }
        if (foreignFields.size() > 1) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " is ambiguous; declare a named APP DDL index and use repository(" + objectType
                    + " by index <name>), or use repository(argument(...), ...) as a compatibility"
                    + " escape hatch.");
            return List.of();
        }
        if (foreignTable == null) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " must reference an APP DDL table with primary keys or declare an APP DDL index.");
            return List.of();
        }
        SppField foreignField = foreignFields.get(0);
        List<String> foreignKeyPaths = appDdlPrimaryKeyPaths(ctx, foreignTable, foreignType, new HashSet<>(),
                "Repository");
        List<KeyTarget> targets = new ArrayList<>();
        for (String foreignKeyPath : foreignKeyPaths) {
            String repositoryObjectPath = objectType + "." + foreignField.getName() + "."
                    + RepositoryHydrationRule.objectIdPath(foreignKeyPath);
            targets.add(new KeyTarget(0, foreignKeyPath, repositoryObjectPath));
            validateRepositoryObjectPath(ctx, targets.get(targets.size() - 1));
        }
        if (targets.isEmpty()) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " must map to APP DDL foreign key target primary keys that can be read from argument(0).");
        }
        return targets;
    }

    default List<KeyTarget> repositoryTargetsFromRoleTakeIndex(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                               AppTable appTable,
                                                               String objectType,
                                                               String foreignType) {
        if (!roleTakesEntity(objectType, foreignType)) {
            return List.of();
        }
        AppTable foreignTable = findAppTableByBusinessType(foreignType);
        if (foreignTable == null) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " must reference an APP DDL table with primary keys or declare an APP DDL index.");
            return List.of();
        }
        List<String> foreignKeyPaths = appDdlPrimaryKeyPaths(ctx, foreignTable, foreignType, new HashSet<>(),
                "Repository");
        if (foreignKeyPaths.isEmpty()) {
            return List.of();
        }
        List<String> roleTakeIndexPaths = repositoryRoleTakeIndexPaths(appTable, foreignType, foreignKeyPaths);
        if (roleTakeIndexPaths.isEmpty()) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " is declared by role take but must match one APP DDL index column on "
                    + appTable.getName() + ".");
            return List.of();
        }
        if (roleTakeIndexPaths.size() != foreignKeyPaths.size()) {
            logSppError(ctx, "Repository " + objectType + " by " + foreignType
                    + " role take index key count does not match " + foreignType + " primary keys.");
            return List.of();
        }
        List<KeyTarget> targets = new ArrayList<>();
        for (int i = 0; i < foreignKeyPaths.size(); i++) {
            targets.add(new KeyTarget(0, foreignKeyPaths.get(i), objectType + "." + roleTakeIndexPaths.get(i)));
        }
        return targets;
    }

    default boolean roleTakesEntity(String roleType, String entityType) {
        for (SppCompilationUnit unit : getSppDomian().getMapsOfClass().values()) {
            if (!(unit instanceof SppRoleMapper mapper) || mapper.getRole() == null
                    || !roleType.equals(mapper.getRole().getName()) || mapper.getEntities() == null) {
                continue;
            }
            for (SppClass entity : mapper.getEntities()) {
                if (entity != null && entityType.equals(entity.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    default List<String> repositoryRoleTakeIndexPaths(AppTable appTable, String foreignType,
                                                      List<String> foreignKeyPaths) {
        List<String> paths = new ArrayList<>();
        for (String foreignKeyPath : foreignKeyPaths) {
            String primaryKeyName = RepositoryHydrationRule.objectIdPath(foreignKeyPath);
            String matchedPath = repositoryRoleTakeIndexPath(appTable, foreignType, primaryKeyName);
            if (matchedPath == null) {
                return List.of();
            }
            paths.add(matchedPath);
        }
        return paths;
    }

    default String repositoryRoleTakeIndexPath(AppTable appTable, String foreignType, String primaryKeyName) {
        String expected = normalizeRepositoryColumn(foreignType + "_" + primaryKeyName);
        for (AppIndex appIndex : appTable.getAppIndexes()) {
            for (String path : appIndex.getPaths()) {
                String platformColumn = appDdlPlatformColumnPath(appTable, path);
                if (platformColumn != null && normalizeRepositoryColumn(platformColumn).equals(expected)) {
                    return platformColumn;
                }
            }
        }
        return null;
    }

    default String normalizeRepositoryColumn(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }

    default List<RoleTakeKeyTarget> roleTakeKeyTargets(String roleType, List<String> platformColumns) {
        List<RoleTakeKeyTarget> targets = new ArrayList<>();
        for (String platformColumn : platformColumns) {
            RoleTakeKeyTarget target = roleTakeKeyTarget(roleType, platformColumn);
            if (target != null) {
                targets.add(target);
            }
        }
        return targets;
    }

    default RoleTakeKeyTarget roleTakeKeyTarget(String roleType, String platformColumn) {
        for (SppCompilationUnit unit : getSppDomian().getMapsOfClass().values()) {
            if (!(unit instanceof SppRoleMapper mapper) || mapper.getRole() == null
                    || !roleType.equals(mapper.getRole().getName()) || mapper.getEntities() == null) {
                continue;
            }
            for (SppClass performer : mapper.getEntities()) {
                RoleTakeKeyTarget target = roleTakeKeyTarget(roleType, performer, platformColumn);
                if (target != null) {
                    return target;
                }
            }
        }
        return null;
    }

    default RoleTakeKeyTarget roleTakeKeyTarget(String roleType, SppClass performer, String platformColumn) {
        if (performer == null || performer.getName() == null || platformColumn == null) {
            return null;
        }
        platformColumn = appDdlPlatformColumnPath(findAppTableByBusinessType(roleType), platformColumn);
        if (platformColumn == null) {
            return null;
        }
        AppTable performerTable = findAppTableByBusinessType(performer.getName());
        List<String> performerPrimaryKeys = performerTable == null
                ? performerReferenceIdentityPaths(performer)
                : appDdlPrimaryKeyPaths(null, performerTable, performer.getName(), new HashSet<>(), "Repository");
        for (String performerPrimaryKey : performerPrimaryKeys) {
            String primaryKeyName = RepositoryHydrationRule.objectIdPath(performerPrimaryKey);
            String expected = normalizeRepositoryColumn(performer.getName() + "_" + primaryKeyName);
            if (!normalizeRepositoryColumn(platformColumn).equals(expected)) {
                continue;
            }
            String performerRuntimePath = rolePerformerRuntimePath(roleType, performer.getName());
            if (performerRuntimePath == null) {
                return null;
            }
            return new RoleTakeKeyTarget(performerRuntimePath + "." + primaryKeyName, platformColumn,
                    performer.getName());
        }
        return null;
    }

    default List<String> performerReferenceIdentityPaths(SppClass performer) {
        if (performer == null || performer.getName() == null) {
            return List.of();
        }
        List<String> candidateNames = List.of(
                Character.toLowerCase(performer.getName().charAt(0)) + performer.getName().substring(1) + "Id",
                "id");
        for (String candidateName : candidateNames) {
            SppField field = performer.getField(candidateName);
            if (field != null) {
                return List.of(performer.getName() + "." + candidateName);
            }
        }
        return performer.getSppFieldList().isEmpty()
                ? List.of()
                : List.of(performer.getName() + "." + performer.getSppFieldList().get(0).getName());
    }

    default String appDdlPlatformColumnPath(AppTable appTable, String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String columnName = path;
        if (path.contains(".")) {
            if (appTable == null || appTable.getEntity() == null) {
                return null;
            }
            String prefix = path.substring(0, path.indexOf('.'));
            if (!appTable.getEntity().getName().equals(prefix)) {
                return null;
            }
            columnName = path.substring(path.indexOf('.') + 1);
        }
        String resolvedColumnName = columnName;
        return appTable == null || appTable.getAppColumns() == null
                ? null
                : appTable.getAppColumns().stream()
                        .filter(column -> resolvedColumnName.equals(column.getName()) && !column.isObjectBacked())
                        .map(AppColumn::getName)
                        .findFirst()
                        .orElse(null);
    }

    default String rolePerformerRuntimePath(String roleType, String performerType) {
        String performerFieldName = rolePerformerFieldName(roleType, performerType);
        if (performerFieldName != null) {
            return performerFieldName;
        }
        if (performerType == null || performerType.isBlank()) {
            return null;
        }
        return Character.toLowerCase(performerType.charAt(0)) + performerType.substring(1);
    }

    default String rolePerformerFieldName(String roleType, String performerType) {
        SppCompilationUnit roleUnit = getSppDomian().getSppClass(roleType);
        if (!(roleUnit instanceof SppClass roleClass)) {
            return null;
        }
        for (SppField field : roleClass.getSppFieldList()) {
            if (field != null && field.getType() != null && performerType.equals(field.getType().getName())) {
                return field.getName();
            }
        }
        return null;
    }

    record RoleTakeKeyTarget(String argumentPath, String platformColumn, String performerType) {
    }

    default List<KeyTarget> repositoryTargetsFromAppDdlIndex(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                             String objectType,
                                                             String indexName) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            logSppError(ctx, "Repository " + objectType
                    + " must map to an APP DDL table with indexes.");
            return List.of();
        }
        List<String> indexPaths = repositoryIndexPathsByName(appTable, indexName);
        if (indexPaths.isEmpty()) {
            logSppError(ctx, "Repository " + objectType + " by index " + indexName
                    + " must match one named APP DDL index on " + appTable.getName() + ".");
            return List.of();
        }
        List<KeyTarget> targets = new ArrayList<>();
        for (String indexPath : indexPaths) {
            RoleTakeKeyTarget roleTakeKey = roleTakeKeyTarget(objectType, indexPath);
            KeyTarget target = roleTakeKey == null
                    ? new KeyTarget(0, appDdlIndexObjectPath(appTable, objectType, indexPath))
                    : new KeyTarget(0, roleTakeKey.performerType() + "."
                    + RepositoryHydrationRule.objectIdPath(roleTakeKey.argumentPath()),
                    objectType + "." + roleTakeKey.platformColumn());
            validateRepositoryObjectPath(ctx, target);
            targets.add(target);
        }
        return targets;
    }

    default List<String> repositoryIndexPathsForType(AppTable appTable, String objectType, String foreignType) {
        List<String> indexPaths = new ArrayList<>();
        for (AppIndex appIndex : appTable.getAppIndexes()) {
            for (String indexPath : appIndex.getPaths()) {
                if (repositoryIndexPathMatches(indexPath, objectType, foreignType)) {
                    indexPaths.add(indexPath);
                }
            }
        }
        return indexPaths;
    }

    default List<String> repositoryIndexPathsByName(AppTable appTable, String indexName) {
        for (AppIndex appIndex : appTable.getAppIndexes()) {
            if (indexName.equals(appIndex.getName())) {
                return appIndex.getPaths();
            }
        }
        return List.of();
    }

    default boolean repositoryIndexPathMatches(String indexPath, String objectType, String foreignType) {
        if (indexPath == null || !indexPath.startsWith(objectType + ".")) {
            return false;
        }
        SppCompilationUnit unit = getSppDomian().getSppClass(objectType);
        if (!(unit instanceof SppClass currentClass)) {
            return false;
        }
        boolean matchedForeignType = false;
        String[] parts = indexPath.split("\\.");
        for (int i = 1; i < parts.length; i++) {
            SppField field = currentClass.getField(parts[i]);
            if (field == null || field.getArrayDimension() != 0) {
                return false;
            }
            boolean last = i == parts.length - 1;
            if (last) {
                return matchedForeignType && isScalarRepositoryField(field);
            }
            if (!(field.getType() instanceof SppClass nextClass)) {
                return false;
            }
            if (foreignType.equals(nextClass.getName())) {
                matchedForeignType = true;
            }
            currentClass = nextClass;
        }
        return false;
    }

    default List<SppField> repositoryForeignKeyFields(AppTable appTable, String foreignType) {
        List<SppField> fields = new ArrayList<>();
        for (AppForeign appForeign : appTable.getForeignKeys()) {
            for (SppFieldReference keyReference : appForeign.getKeys()) {
                SppField field = keyReference.getSppField();
                if (field == null || field.getType() == null) {
                    continue;
                }
                boolean declaredMatch = appForeign.getForeignReference() != null
                        && foreignType.equals(appForeign.getForeignReference().getName());
                boolean fieldTypeMatch = foreignType.equals(field.getType().getName());
                if (declaredMatch || fieldTypeMatch) {
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    default List<String> snapshotPathsFromAppDdl(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                 String objectType) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            logSppError(ctx, "Snapshot " + objectType
                    + " must map to an APP DDL table with primary keys.");
            return List.of();
        }
        List<String> roleTakePrimaryKeys = snapshotPathsFromRoleTakePrimaryKeys(ctx, appTable, objectType);
        if (!roleTakePrimaryKeys.isEmpty()) {
            return roleTakePrimaryKeys;
        }
        return appDdlPrimaryKeyPaths(ctx, appTable, objectType, new HashSet<>(), "Snapshot");
    }

    default List<String> snapshotPathsFromRoleTakePrimaryKeys(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                              AppTable appTable,
                                                              String objectType) {
        List<String> platformPrimaryKeys = platformPrimaryKeys(appTable);
        if (platformPrimaryKeys.isEmpty()) {
            return List.of();
        }
        List<RoleTakeKeyTarget> roleTakeKeys = roleTakeKeyTargets(objectType, platformPrimaryKeys);
        if (roleTakeKeys.isEmpty()) {
            return List.of();
        }
        if (roleTakeKeys.size() != platformPrimaryKeys.size()) {
            logSppError(ctx, "Snapshot " + objectType
                    + " has APP DDL platform primary keys that only partially match take(...) performers.");
            return List.of();
        }
        return roleTakeKeys.stream()
                .map(this::roleTakeRepositoryObjectPath)
                .toList();
    }

    default List<String> snapshotPathsFromAppDdlIndex(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                      String objectType,
                                                      String referenceType) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            logSppError(ctx, "Snapshot " + objectType
                    + " must map to an APP DDL table with indexes.");
            return List.of();
        }
        List<String> indexPaths = repositoryIndexPathsForType(appTable, objectType, referenceType);
        if (indexPaths.isEmpty()) {
            logSppError(ctx, "Snapshot " + objectType + " by " + referenceType
                    + " must match one APP DDL index on " + appTable.getName() + ".");
        }
        return indexPaths;
    }

    default List<String> snapshotPathsFromNamedAppDdlIndex(org.antlr.v4.runtime.ParserRuleContext ctx,
                                                           String objectType,
                                                           String indexName) {
        AppTable appTable = findAppTableByBusinessType(objectType);
        if (appTable == null) {
            logSppError(ctx, "Snapshot " + objectType
                    + " must map to an APP DDL table with indexes.");
            return List.of();
        }
        List<String> indexPaths = repositoryIndexPathsByName(appTable, indexName);
        if (indexPaths.isEmpty()) {
            logSppError(ctx, "Snapshot " + objectType + " by index " + indexName
                    + " must match one named APP DDL index on " + appTable.getName() + ".");
        }
        return indexPaths.stream()
                .map(indexPath -> appDdlIndexObjectPath(appTable, objectType, indexPath))
                .toList();
    }

    default String appDdlIndexObjectPath(AppTable appTable, String objectType, String indexPath) {
        if (indexPath == null || indexPath.contains(".")) {
            return indexPath;
        }
        if (appTable == null || appTable.getEntity() == null || !objectType.equals(appTable.getEntity().getName())) {
            return indexPath;
        }
        if (appTable.getEntity().getField(indexPath) != null) {
            return objectType + "." + indexPath;
        }
        String objectPath = objectPathForPlatformIndexColumn(appTable, indexPath);
        if (objectPath != null) {
            return objectType + "." + objectPath;
        }
        for (AppColumn column : appTable.getAppColumns()) {
            if (indexPath.equals(column.getName()) && !column.isObjectBacked()) {
                return objectType + "." + indexPath;
            }
        }
        return indexPath;
    }

    default String objectPathForPlatformIndexColumn(AppTable appTable, String columnName) {
        if (appTable == null || appTable.getEntity() == null || columnName == null || columnName.isBlank()) {
            return null;
        }
        for (AppColumn column : appTable.getAppColumns()) {
            if (columnName.equals(column.getName()) && !column.isObjectBacked()) {
                return objectPathForGeneratedColumn(appTable, appTable.getEntity(), "", columnName,
                        false, new HashSet<>());
            }
        }
        return null;
    }

    default String objectPathForGeneratedColumn(AppTable appTable, SppClass currentClass, String pathPrefix,
                                                String columnName, boolean duplicateTypeField,
                                                Set<String> visitingTypes) {
        if (appTable == null || currentClass == null || columnName == null
                || !visitingTypes.add(currentClass.getName())) {
            return null;
        }
        for (SppLocalVar field : currentClass.getSppFieldList()) {
            if (!(field instanceof SppField sppField) || field.getArrayDimension() != 0) {
                continue;
            }
            String objectPath = pathPrefix.isBlank() ? field.getName() : pathPrefix + "." + field.getName();
            if (isScalarRepositoryField(sppField)) {
                String generatedColumn = generatedAppIndexColumnName(appTable, pathPrefix, field.getName(),
                        duplicateTypeField);
                if (columnName.equals(generatedColumn)) {
                    visitingTypes.remove(currentClass.getName());
                    return objectPath;
                }
                continue;
            }
            if (field.getType() instanceof SppClass nestedClass) {
                String generatedPrefix = generatedAppIndexColumnName(appTable, pathPrefix, field.getName(),
                        duplicateTypeField);
                String nestedPath = objectPathForGeneratedColumn(appTable, nestedClass, objectPath, columnName,
                        containsSameType(currentClass, field), visitingTypes);
                if (nestedPath != null) {
                    visitingTypes.remove(currentClass.getName());
                    return nestedPath;
                }
                String prefixMatchedPath = objectPathForGeneratedColumn(appTable, nestedClass, generatedPrefix,
                        columnName, containsSameType(currentClass, field), visitingTypes);
                if (prefixMatchedPath != null) {
                    visitingTypes.remove(currentClass.getName());
                    return prefixMatchedPath;
                }
            }
        }
        visitingTypes.remove(currentClass.getName());
        return null;
    }

    default String generatedAppIndexColumnName(AppTable appTable, String prefix, String fieldName,
                                               boolean duplicateTypeField) {
        if (prefix == null || prefix.isBlank()) {
            return fieldName;
        }
        String pascalName = NameUtil.firstToLowerCase(prefix, false)
                + NameUtil.firstToLowerCase(fieldName, false);
        return switch (appTableNamingType(appTable, duplicateTypeField)) {
            case "lowercase" -> fieldName.toLowerCase(Locale.ROOT);
            case "UPPERCASE" -> fieldName.toUpperCase(Locale.ROOT);
            case "camelCase" -> NameUtil.firstToLowerCase(pascalName, true);
            case "PascalCase" -> pascalName;
            case "pascallowercase" -> pascalName.toLowerCase(Locale.ROOT);
            case "PASCALUPPERCASE" -> pascalName.toUpperCase(Locale.ROOT);
            case "snake_case" -> (prefix + "_" + fieldName).toLowerCase(Locale.ROOT);
            default -> (prefix + "_" + fieldName).toLowerCase(Locale.ROOT);
        };
    }

    default String appTableNamingType(AppTable appTable, boolean duplicateTypeField) {
        AppIndexNamingConfig namingConfig = new AppIndexNamingConfig();
        if (appTable != null) {
            for (AppTables appTables : getCurrentRuleBlock().getAppTables()) {
                if (appTables.getAppTableList().contains(appTable)) {
                    applyInsideEntityNamingConfig(namingConfig, appTables.getAnnotations());
                    break;
                }
            }
            applyInsideEntityNamingConfig(namingConfig, appTable.getAnnotations());
        }
        return duplicateTypeField ? namingConfig.dupNamingType() : namingConfig.namingType();
    }

    default void applyInsideEntityNamingConfig(AppIndexNamingConfig namingConfig,
                                               List<AnnotationDefine> annotations) {
        if (namingConfig == null || annotations == null) {
            return;
        }
        for (AnnotationDefine annotation : annotations) {
            if (!"insideEntity".equals(annotation.getName())) {
                continue;
            }
            String namingType = annotation.getParameters().get("namingType");
            if (namingType != null && !namingType.isBlank()) {
                namingConfig.namingType = namingType;
            }
            String dupNamingType = annotation.getParameters().get("dupNamingType");
            if (dupNamingType != null && !dupNamingType.isBlank()) {
                namingConfig.dupNamingType = dupNamingType;
            }
        }
    }

    class AppIndexNamingConfig {
        private String namingType = "snake_case";
        private String dupNamingType;

        private String namingType() {
            return namingType;
        }

        private String dupNamingType() {
            return dupNamingType == null ? namingType : dupNamingType;
        }
    }

    default boolean containsSameType(SppClass sppClass, SppLocalVar localVar) {
        if (sppClass == null || localVar == null || localVar.getType() == null) {
            return false;
        }
        int count = 0;
        for (SppLocalVar field : sppClass.getSppFieldList()) {
            if (field.getType() != null
                    && field.getType().getName().equals(localVar.getType().getName())
                    && field.getArrayDimension() == localVar.getArrayDimension()) {
                count++;
                if (count > 1) {
                    return true;
                }
            }
        }
        return false;
    }

    default List<String> appDdlPrimaryKeyPaths(org.antlr.v4.runtime.ParserRuleContext ctx,
                                               AppTable appTable,
                                               String rootType,
                                               Set<String> visitingTypes) {
        return appDdlPrimaryKeyPaths(ctx, appTable, rootType, visitingTypes, "Repository");
    }

    default List<String> appDdlPrimaryKeyPaths(org.antlr.v4.runtime.ParserRuleContext ctx,
                                               AppTable appTable,
                                               String rootType,
                                               Set<String> visitingTypes,
                                               String ruleName) {
        if (appTable == null || appTable.getEntity() == null
                || !visitingTypes.add(appTable.getEntity().getName())) {
            return List.of();
        }
        List<String> paths = new ArrayList<>();
        if ("Repository".equals(ruleName) && visitingTypes.size()>1 && appTable.isIndependentIdentity()
                && platformPrimaryKeys(appTable).size()==1) {
            visitingTypes.remove(appTable.getEntity().getName());
            return List.of(rootType+"."+platformPrimaryKeys(appTable).get(0));
        }
        for (SppFieldReference primaryKey : appTable.getPrimaryKeys()) {
            SppField field = primaryKey.getSppField();
            if (field == null) {
                continue;
            }
            String primaryKeyPath = primaryKeyObjectPath(primaryKey);
            String roleTakePrimaryKeyPath = roleTakePrimaryKeyPath(rootType, appTable, primaryKeyPath);
            if (roleTakePrimaryKeyPath != null) {
                paths.add(roleTakePrimaryKeyPath);
                continue;
            }
            appendPrimaryKeyFieldPaths(ctx, paths, rootType, primaryKeyPath, field,
                    visitingTypes, ruleName);
        }
        for (AppColumn appColumn : appTable.getAppColumns()) {
            if (!appColumn.isPrimaryKey()) {
                continue;
            }
            if (!appColumn.isObjectBacked()) {
                if (appTable.getEntity().getField(appColumn.getName()) != null) {
                    paths.add(rootType + "." + appColumn.getName());
                    continue;
                }
                RoleTakeKeyTarget roleTakeKey = roleTakeKeyTarget(rootType, appColumn.getName());
                if (roleTakeKey != null) {
                    paths.add(rootType + "." + roleTakeKey.argumentPath());
                    continue;
                }
                logSppError(ctx, ruleName + " " + rootType + " cannot infer APP DDL primary key "
                        + appColumn.getName() + " because it is not a business object field; declare a business "
                        + "primarykey(...), APP DDL index, or use " + ruleName.toLowerCase(Locale.ROOT)
                        + "(argument(index, path)) as a compatibility escape hatch.");
                continue;
            }
            paths.add(rootType + "." + appColumn.getName());
        }
        visitingTypes.remove(appTable.getEntity().getName());
        return paths;
    }

    default String roleTakePrimaryKeyPath(String rootType, AppTable appTable, String primaryKeyPath) {
        if (rootType == null || appTable == null || primaryKeyPath == null || primaryKeyPath.isBlank()) {
            return null;
        }
        for (String platformColumn : platformPrimaryKeys(appTable)) {
            RoleTakeKeyTarget roleTakeKey = roleTakeKeyTarget(rootType, platformColumn);
            if (roleTakeKey == null) {
                continue;
            }
            String performerObjectIdPath = RepositoryHydrationRule.objectIdPath(roleTakeKey.argumentPath());
            if (primaryKeyPath.equals(platformColumn)
                    || primaryKeyPath.equals(roleTakeKey.argumentPath())
                    || primaryKeyPath.equals(performerObjectIdPath)) {
                return rootType + "." + roleTakeKey.argumentPath();
            }
        }
        return null;
    }

    default void appendPrimaryKeyFieldPaths(org.antlr.v4.runtime.ParserRuleContext ctx,
                                            List<String> paths,
                                            String rootType,
                                            String prefix,
                                            SppField field,
                                            Set<String> visitingTypes,
                                            String ruleName) {
        if (field.getArrayDimension() != 0) {
            logSppError(ctx, ruleName + " " + rootType + " cannot infer array primary key " + prefix + ".");
            return;
        }
        if (isScalarRepositoryField(field)) {
            paths.add(rootType + "." + prefix);
            return;
        }
        AppTable targetTable = field.getType() == null ? null : findAppTableByBusinessType(field.getType().getName());
        if (targetTable == null) {
            logSppError(ctx, ruleName + " " + rootType + " primary key " + prefix
                    + " must reference an APP DDL table.");
            return;
        }
        for (String nestedPath : appDdlPrimaryKeyPaths(ctx, targetTable, field.getType().getName(), visitingTypes,
                ruleName)) {
            paths.add(rootType + "." + prefix + "." + RepositoryHydrationRule.objectIdPath(nestedPath));
        }
    }

    default boolean isScalarRepositoryField(SppField field) {
        return field.getType() == null
                || field.getType().getType() == null
                || field.getType().getType() == IConstance.CompilationUnitType.Enum;
    }

    default String primaryKeyObjectPath(SppFieldReference primaryKey) {
        if (primaryKey == null) {
            return "";
        }
        String objectPath = primaryKey.getObjectPath();
        if (objectPath != null && !objectPath.isBlank()) {
            return objectPath;
        }
        return primaryKey.getSppField() == null ? "" : primaryKey.getSppField().getName();
    }

    default AppTable findAppTableByBusinessType(String businessType) {
        return getSppDomian().resolveAppTable(businessType);
    }

    default boolean hasFieldPath(SppClass objectClass, String fieldPath) {
        SppClass currentClass = objectClass;
        String[] parts = fieldPath.split("\\.");
        for (int i = 0; i < parts.length; i++) {
            SppField field = currentClass.getField(parts[i]);
            if (field == null) {
                return false;
            }
            if (i < parts.length - 1) {
                if (!(field.getType() instanceof SppClass nestedClass)) {
                    return false;
                }
                currentClass = nestedClass;
            }
        }
        return true;
    }
}
