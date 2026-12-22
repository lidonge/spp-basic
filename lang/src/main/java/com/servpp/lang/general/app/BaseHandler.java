package com.servpp.lang.general.app;

import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.models.app.AppForm;
import com.servpp.lang.models.app.PushGroup;
import com.servpp.lang.models.app.StringCollation;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.TerminalNode;


/**
 * @author lidong@date 2023-11-22@version 1.0
 */
public abstract class BaseHandler implements IHeaderHandler, IPrimaryHandler,
        IMapperHandler, IScopeHandler, IServicesHandler, IAnnotateHandler, ITablesHandler, IPhyHandler,
        IQuantumStoreHandler {
    @Override public void enterAbsoluteExpr(AppParser.AbsoluteExprContext ctx) { }
    @Override public void exitAbsoluteExpr(AppParser.AbsoluteExprContext ctx) { }
    @Override public void enterPowerExpr(AppParser.PowerExprContext ctx) { }
    @Override public void exitPowerExpr(AppParser.PowerExprContext ctx) { }
    @Override public void enterNumericPropertyCallExpr(AppParser.NumericPropertyCallExprContext ctx) { }
    @Override public void exitNumericPropertyCallExpr(AppParser.NumericPropertyCallExprContext ctx) { }
    @Override public void enterMemberExpr(AppParser.MemberExprContext ctx) { }
    @Override public void exitMemberExpr(AppParser.MemberExprContext ctx) { }
    /** A deployment can declare missing numeric inputs on an unchanged upstream model. */
    @Override public void enterNullableFields(AppParser.NullableFieldsContext ctx) {
        for (var name : ctx.fields) {
            String[] path = name.getText().split("\\.");
            var field = path.length == 2 && getSppDomian().getSppClass(path[0]) instanceof com.servpp.lang.models.SppClass owner
                    ? owner.getField(path[1]) : null;
            if (field == null || !(field.defaultsToZero() || field.isNullableNumeric()))
                logSppError(name, "Expected a scalar numeric field for nullable: " + name.getText());
            else field.setNullableNumeric(true);
        }
    }
    @Override public void exitNullableFields(AppParser.NullableFieldsContext ctx) { }

    @Override public void enterDecimalRepresentation(AppParser.DecimalRepresentationContext ctx) {
        try {
            boolean wide = switch (ctx.representation.getText()) {
                case "long128" -> true;
                case "long" -> false;
                default -> throw new IllegalArgumentException("Expected long or long128 decimal representation.");
            };
            var representation = new com.servpp.lang.models.app.RuleBlock.DecimalRepresentation(
                    Integer.parseInt(ctx.decimalPrecision.getText()), Integer.parseInt(ctx.decimalScale.getText()), wide);
            if (!ctx.storedFields.isEmpty()) {
                for (var field : ctx.storedFields) getCurrentRuleBlock().declareFieldStorage(field.getText(), representation);
                return;
            }
            getCurrentRuleBlock().declareDecimal(representation, ctx.defaultType != null);
        } catch (IllegalArgumentException error) {
            logSppError(ctx, error.getMessage());
        }
    }

    @Override public void exitDecimalRepresentation(AppParser.DecimalRepresentationContext ctx) { }

    @Override public void enterHostedSetting(AppParser.HostedSettingContext ctx) {
        String key = ctx.keys.stream().map(org.antlr.v4.runtime.Token::getText).collect(java.util.stream.Collectors.joining("."));
        String value = ctx.values.stream().map(org.antlr.v4.runtime.Token::getText).collect(java.util.stream.Collectors.joining());
        try {
            getCurrentRuleBlock().declareHostedSetting(key, value);
        } catch (IllegalArgumentException error) {
            logSppError(ctx, error.getMessage());
        }
    }

    @Override public void exitHostedSetting(AppParser.HostedSettingContext ctx) { }

    @Override public void enterSchedule(AppParser.ScheduleContext ctx) {
        var schedule = new com.servpp.lang.models.app.ServiceSchedule(ctx.scheduled.getText(),
                ctx.triggers.stream().map(org.antlr.v4.runtime.Token::getText).toList(),
                ctx.argumentList != null
                        ? ctx.participants.stream().map(ParserRuleContext::getText).toList() : null);
        getSppDomian().recordSource(schedule, ctx.getStart());
        getCurrentRuleBlock().getSchedules().add(schedule);
    }
    @Override public void exitSchedule(AppParser.ScheduleContext ctx) { }
    @Override public void enterScheduleParticipant(AppParser.ScheduleParticipantContext ctx) { }
    @Override public void exitScheduleParticipant(AppParser.ScheduleParticipantContext ctx) { }

    @Override public void enterPushGroupValue(AppParser.PushGroupValueContext ctx) {
        getCurrentRuleBlock().getGroupValues().add(new com.servpp.lang.models.app.RuleBlock.GroupValue(
                ctx.groupName.getText(), ctx.valueType.getText(), ctx.ownerType.getText(), ctx.key.getText()));
    }

    @Override public void exitPushGroupValue(AppParser.PushGroupValueContext ctx) { }

    @Override public void enterPushRollbackCheck(AppParser.PushRollbackCheckContext ctx) {
        if (getCurrentRuleBlock().getPushRollbackChecks().putIfAbsent(ctx.trigger.getText(), ctx.check.getText()) != null)
            logSppError(ctx, "Duplicate push rollback check for " + ctx.trigger.getText());
    }

    @Override public void exitPushRollbackCheck(AppParser.PushRollbackCheckContext ctx) { }

    @Override public void enterArrayBinding(AppParser.ArrayBindingContext ctx) {
        if (ctx.implementationClass != null) {
            var params = new java.util.LinkedHashMap<String, String>();
            for (int i = 0; i < ctx.paramNames.size(); i++)
                if (params.put(ctx.paramNames.get(i).getText(), normalizeConfigValue(ctx.paramValues.get(i).getText())) != null)
                    logSppError(ctx, "Duplicate implementation parameter " + ctx.paramNames.get(i).getText());
            var binding = new com.servpp.lang.models.app.RuleBlock.CollectionBinding(
                    normalizeConfigValue(ctx.implementationClass.getText()), params);
            if (ctx.rowType != null) {
                try {
                    getCurrentRuleBlock().bindRows(ctx.rowType.getText(), binding);
                } catch (IllegalArgumentException error) {
                    logSppError(ctx, error.getMessage());
                }
                return;
            }
            for (var field : ctx.fields)
                if (getCurrentRuleBlock().getRingArrays().contains(field.getText())
                        || getCurrentRuleBlock().getCollectionBindings().putIfAbsent(field.getText(), binding) != null)
                    logSppError(ctx, "Duplicate array implementation binding for " + field.getText());
            return;
        }
        if (!"ring".equals(ctx.implementation.getText())) {
            logSppError(ctx, "Unknown array implementation " + ctx.implementation.getText());
            return;
        }
        for (var field : ctx.fields) {
            if (getCurrentRuleBlock().getCollectionBindings().containsKey(field.getText())
                    || !getCurrentRuleBlock().getRingArrays().add(field.getText()))
                logSppError(ctx, "Duplicate array implementation binding for " + field.getText());
        }
    }

    @Override public void exitArrayBinding(AppParser.ArrayBindingContext ctx) { }

    @Override public void enterPushGroup(AppParser.PushGroupContext ctx) {
        var group = new PushGroup(ctx.name.getText(),
                ctx.members.stream().map(org.antlr.v4.runtime.Token::getText).toList(),
                ctx.codec == null ? null : ctx.codec.getText());
        getSppDomian().recordSource(group, ctx.getStart());
        getCurrentRuleBlock().getPushGroups().add(group);
    }
    @Override public void exitPushGroup(AppParser.PushGroupContext ctx) { }

    @Override public void enterPushdownCheck(AppParser.PushdownCheckContext ctx) {
        var rules = getCurrentRuleBlock();
        if (rules.getStrictPushdown() != null) {
            logSppError(ctx, "Duplicate strict pushdown check.");
            return;
        }
        getSppDomian().recordSource(ctx, ctx.getStart());
        rules.setStrictPushdown(getSppDomian().sourceOf(ctx));
    }
    @Override public void exitPushdownCheck(AppParser.PushdownCheckContext ctx) { }

    @Override public void enterPushdown(AppParser.PushdownContext ctx) {
        var declaration = new com.servpp.lang.models.PushdownCompiler.Declaration(ctx.calculate.getText(), ctx.pool.getText());
        getSppDomian().recordSource(declaration, ctx.getStart());
        getCurrentRuleBlock().getPushdowns().add(declaration);
    }

    @Override public void exitPushdown(AppParser.PushdownContext ctx) { }

    @Override public void enterLegacyForm(AppParser.LegacyFormContext ctx) {
        try {
            getCurrentRuleBlock().getForms().add(new AppForm(ctx.name.getText(), ctx.role == null ? ctx.name.getText() : ctx.role.getText(), normalizeConfigValue(ctx.code.getText()),
                    Integer.parseInt(ctx.size.getText()), ctx.shared == null ? null : ctx.shared.getText(),
                    ctx.formItem().stream().map(BaseHandler::formItem).toList()));
        } catch (NumberFormatException ex) { logSppError(ctx, "Form dimensions must be decimal integers in range."); }
    }
    private static AppForm.Item formItem(AppParser.FormItemContext ctx) {
        return new AppForm.Item(ctx.name.getText(), integer(ctx.pos), integer(ctx.size), integer(ctx.count),
                integer(ctx.decimalPrecision), integer(ctx.decimalScale), ctx.date != null,
                ctx.formItem().stream().map(BaseHandler::formItem).toList());
    }
    private static Integer integer(org.antlr.v4.runtime.Token value) {
        return value == null ? null : Integer.valueOf(value.getText());
    }
    @Override public void enterFormHeader(AppParser.FormHeaderContext ctx) {
        try {
            if (getCurrentRuleBlock().getFormHeaders().putIfAbsent(ctx.name.getText(),
                    ctx.formItem().stream().map(BaseHandler::formItem).toList()) != null)
                logSppError(ctx, "Duplicate form header " + ctx.name.getText());
        } catch (NumberFormatException ex) { logSppError(ctx, "Header dimensions must be decimal integers in range."); }
    }
    @Override public void exitLegacyForm(AppParser.LegacyFormContext ctx) { }
    @Override public void exitFormHeader(AppParser.FormHeaderContext ctx) { }
    @Override public void enterFormItem(AppParser.FormItemContext ctx) { }
    @Override public void exitFormItem(AppParser.FormItemContext ctx) { }
    @Override public void enterTechnicalServices(AppParser.TechnicalServicesContext ctx) {
        var names = getCurrentRuleBlock().getTechnicalServices().names();
        // The first Identifier is the contextual technical keyword.
        for (int index = 1; index < ctx.Identifier().size(); index++) {
            String name = ctx.Identifier(index).getText();
            if (!names.add(name)) logSppError(ctx, "Duplicate technical service " + name);
        }
    }
    @Override public void exitTechnicalServices(AppParser.TechnicalServicesContext ctx) { }
    @Override public void enterServiceInterception(AppParser.ServiceInterceptionContext ctx) {
        var targets = ctx.interceptionTargets().getText().equals("services") ? java.util.List.of("services")
                : ctx.interceptionTargets().Identifier().stream().map(node -> node.getText()).toList();
        for (var hook : ctx.interceptionHook()) getCurrentRuleBlock().getTechnicalServices().hooks().add(
                new com.servpp.lang.models.app.TechnicalServices.Hook(targets, hook.interceptionPhase().getText(),
                        hook.Identifier().stream().filter(node -> hook.target == null || node.getSymbol() != hook.target)
                                .map(node -> node.getText()).toList(),
                        hook.target == null ? null : hook.target.getText()));
    }
    @Override public void exitServiceInterception(AppParser.ServiceInterceptionContext ctx) { }
    @Override public void enterSerialRule(AppParser.SerialRuleContext ctx) {
        var rule = new com.servpp.lang.models.app.AppSerialRule(ctx.name.getText(), ctx.engine.getText());
        if (getCurrentRuleBlock().getSerialRules().putIfAbsent(rule.getName(), rule) != null)
            logSppError(ctx, "Duplicate serial rule " + rule.getName());
        getCurrentRuleBlock().setCurrentSerialRule(rule);
    }
    @Override public void exitSerialRule(AppParser.SerialRuleContext ctx) { }
    @Override public void enterSerialItem(AppParser.SerialItemContext ctx) {
        var rule = getCurrentRuleBlock().getCurrentSerialRule();
        String kind = ctx.getChild(0).getText();
        switch (kind) {
            case "scope" -> {
                if (rule.isScopeDeclared()) logSppError(ctx, "Duplicate scope in serial rule " + rule.getName());
                rule.markScopeDeclared();
                for (var field : ctx.scopeFields) {
                    if (rule.getScope().contains(field.getText())) logSppError(ctx, "Duplicate scope field " + field.getText() + " in serial rule " + rule.getName());
                    else rule.getScope().add(field.getText());
                }
            }
            case "range" -> {
                if (rule.isRangeDeclared()) { logSppError(ctx, "Duplicate range in serial rule " + rule.getName()); return; }
                String[] bounds = ctx.SerialRange().getText().split("\\.\\.");
                try {
                    long min = Long.parseLong(bounds[0]), max = Long.parseLong(bounds[1]);
                    if (min > max) logSppError(ctx, "Serial rule " + rule.getName() + " range start exceeds its end.");
                    rule.setRange(min, max, ctx.Identifier().size() > 1);
                } catch (NumberFormatException ex) { logSppError(ctx, "Serial rule " + rule.getName() + " range bounds must be decimal integers in range."); }
            }
            case "format" -> {
                if (rule.isFormatDeclared()) logSppError(ctx, "Duplicate format in serial rule " + rule.getName());
                rule.setFormat(normalizeConfigValue(ctx.StringLiteral().getText()));
            }
            default -> {
                if (rule.isGapless()) logSppError(ctx, "Duplicate gapless in serial rule " + rule.getName());
                rule.setGapless(true);
            }
        }
    }
    @Override public void exitSerialItem(AppParser.SerialItemContext ctx) { }
    @Override public void enterInterceptionTargets(AppParser.InterceptionTargetsContext ctx) { }
    @Override public void exitInterceptionTargets(AppParser.InterceptionTargetsContext ctx) { }
    @Override public void enterInterceptionHook(AppParser.InterceptionHookContext ctx) { }
    @Override public void exitInterceptionHook(AppParser.InterceptionHookContext ctx) { }
    @Override public void enterInterceptionPhase(AppParser.InterceptionPhaseContext ctx) { }
    @Override public void exitInterceptionPhase(AppParser.InterceptionPhaseContext ctx) { }
    @Override public void enterPhyTechnicalService(AppParser.PhyTechnicalServiceContext ctx) {
        String name = ctx.Identifier(2).getText();
        var config = new java.util.LinkedHashMap<String,String>();
        for (var item : ctx.phyConfig()) {
            String key = item.phyConfigName().getText();
            if (config.putIfAbsent(key, normalizeConfigValue(item.phyConfigValue().getText())) != null)
                logSppError(ctx, "Duplicate technical service config " + name + "." + key);
        }
        var implementation = new com.servpp.lang.models.app.TechnicalServices.Implementation(
                normalizeConfigValue(ctx.phyTechnicalImplementation().StringLiteral().getText()), java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(config)));
        if (getCurrentRuleBlock().getTechnicalServices().implementations().putIfAbsent(name, implementation) != null)
            logSppError(ctx, "Duplicate technical implementation " + name);
    }
    @Override public void exitPhyTechnicalService(AppParser.PhyTechnicalServiceContext ctx) { }
    @Override public void enterPhyTechnicalImplementation(AppParser.PhyTechnicalImplementationContext ctx) { }
    @Override public void exitPhyTechnicalImplementation(AppParser.PhyTechnicalImplementationContext ctx) { }
    @Override public void enterReplyTemplate(AppParser.ReplyTemplateContext ctx) {
        var templates = getCurrentRuleBlock().getReplyFormats().templates();
        if (templates.putIfAbsent(ctx.key.getText(), ctx.StringLiteral().getText()) != null)
            logSppError(ctx, "[APP_I18N_DUPLICATE_TEMPLATE] " + ctx.key.getText());
    }
    @Override public void exitReplyTemplate(AppParser.ReplyTemplateContext ctx) { }

    @Override public void enterReplyFormat(AppParser.ReplyFormatContext ctx) {
        var arguments = new java.util.LinkedHashMap<String, String>();
        for (var arg : ctx.replyArgument())
            if (arguments.putIfAbsent(arg.name.getText(), arg.replyField().getText()) != null)
                logSppError(arg, "[APP_I18N_DUPLICATE_ARGUMENT] " + arg.name.getText());
        var services = ctx.getParent() instanceof AppParser.AnnotateBodyContext body
                ? body.annotateBodyIdentifier().stream().map(node -> node.getText()).toList()
                : java.util.List.<String>of();
        getCurrentRuleBlock().getReplyFormats().formats().add(new com.servpp.lang.models.app.ReplyFormats.Format(
                services, ctx.target.getText(), ctx.key == null ? null : ctx.key.getText(),
                ctx.source == null ? null : ctx.source.getText(), arguments));
    }
    @Override public void exitReplyFormat(AppParser.ReplyFormatContext ctx) { }
    @Override public void enterReplyField(AppParser.ReplyFieldContext ctx) { }
    @Override public void exitReplyField(AppParser.ReplyFieldContext ctx) { }
    @Override public void enterReplyArgument(AppParser.ReplyArgumentContext ctx) { }
    @Override public void exitReplyArgument(AppParser.ReplyArgumentContext ctx) { }
    @Override public void enterReplyIdentifier(AppParser.ReplyIdentifierContext ctx) { }
    @Override public void exitReplyIdentifier(AppParser.ReplyIdentifierContext ctx) { }

    @Override public void enterLocalePresentation(AppParser.LocalePresentationContext ctx) {
        String locale = normalizeConfigValue(ctx.locale.getText());
        var settings = getCurrentRuleBlock().getReplyFormats().presentation()
                .computeIfAbsent(locale, unused -> new java.util.LinkedHashMap<>());
        for (int i = 0; i < ctx.kind.size(); i++) {
            String kind = ctx.kind.get(i).getText();
            String pattern = normalizeConfigValue(ctx.pattern.get(i).getText());
            try {
                if (kind.equals("number"))
                    new java.text.DecimalFormat(pattern, java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(locale)));
                else java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.forLanguageTag(locale));
                settings.put(kind, pattern);
            } catch (IllegalArgumentException failure) {
                logSppError(ctx, "[APP_I18N_INVALID_PATTERN] " + locale + " " + kind + " " + failure.getMessage());
            }
        }
    }
    @Override public void exitLocalePresentation(AppParser.LocalePresentationContext ctx) { }
    @Override public void enterInternationalization(AppParser.InternationalizationContext ctx) {
        var locales = ctx.StringLiteral().stream().map(node -> normalizeConfigValue(node.getText())).toList();
        if (getCurrentRuleBlock().getDefaultLocale() != null) logSppError(ctx.getStart().getLine(), ctx.getStart().getCharPositionInLine(), "Duplicate i18n declaration");
        getCurrentRuleBlock().setDefaultLocale(locales.get(0));
        getCurrentRuleBlock().setSupportedLocales(locales.subList(1, locales.size()));
    }
    @Override public void exitInternationalization(AppParser.InternationalizationContext ctx) { }
    @Override public void enterPhyTranslations(AppParser.PhyTranslationsContext ctx) {
        String locale = normalizeConfigValue(ctx.StringLiteral().getText());
        var translations = getCurrentRuleBlock().getConstantTranslations().computeIfAbsent(locale, key -> new java.util.LinkedHashMap<>());
        for (int index = 0; index < ctx.Identifier().size(); index++) {
            String name = ctx.Identifier(index).getText();
            if (translations.putIfAbsent(name, ctx.phyConfigValue(index).getText()) != null)
                logSppError(ctx.getStart().getLine(), ctx.getStart().getCharPositionInLine(), "Duplicate constant translation " + locale + "." + name);
        }
    }
    @Override public void exitPhyTranslations(AppParser.PhyTranslationsContext ctx) { }

    @Override public void enterPhyI18nResources(AppParser.PhyI18nResourcesContext ctx) {
        String location = normalizeConfigValue(ctx.StringLiteral(0).getText());
        try {
            var directory = com.servpp.lang.CompilationResources.resolve(getAntlrFile(),location);
            getCurrentRuleBlock().getReplyFormats().setResourceDirectory(directory);
            if (java.nio.file.Files.notExists(directory)) return;
            java.util.List<java.nio.file.Path> files;
            try (var paths = java.nio.file.Files.list(directory)) {
                files = paths.filter(path -> path.getFileName().toString().endsWith(".properties")).sorted().toList();
            }
            var locales = new java.util.ArrayList<String>();
            for (var file : files) {
                String filename = file.getFileName().toString();
                String locale = filename.substring(0, filename.length() - ".properties".length());
                locales.add(locale);
                var values = new java.util.Properties() {
                    @Override public synchronized Object put(Object key, Object value) {
                        if (containsKey(key)) throw new IllegalArgumentException("Duplicate translation " + locale + "." + key);
                        return super.put(key, value);
                    }
                };
                try (var reader = java.nio.file.Files.newBufferedReader(file, java.nio.charset.StandardCharsets.UTF_8)) { values.load(reader); }
                var target = getCurrentRuleBlock().getConstantTranslations().computeIfAbsent(locale, key -> new java.util.LinkedHashMap<>());
                for (String name : values.stringPropertyNames()) {
                    String value = quoteTranslation(values.getProperty(name));
                    if (target.putIfAbsent(name, value) != null) throw new IllegalArgumentException("Duplicate translation " + locale + "." + name);
                }
            }
            if (getCurrentRuleBlock().getSupportedLocales().isEmpty()) getCurrentRuleBlock().setSupportedLocales(locales);
            if (ctx.StringLiteral().size() > 1) {
                String locale = normalizeConfigValue(ctx.StringLiteral(1).getText());
                if (getCurrentRuleBlock().getDefaultLocale() != null && !locale.equals(getCurrentRuleBlock().getDefaultLocale()))
                    throw new IllegalArgumentException("Conflicting APP/PHY default locale");
                getCurrentRuleBlock().setDefaultLocale(locale);
            }
        } catch (java.io.IOException | IllegalArgumentException failure) { logSppError(ctx, failure.getMessage()); }
    }
    @Override public void exitPhyI18nResources(AppParser.PhyI18nResourcesContext ctx) { }
    private String quoteTranslation(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (char character : value.toCharArray()) {
            if (character == '\\' || character == '"') result.append('\\').append(character);
            else if (character < 32) result.append(String.format("\\u%04x", (int)character));
            else result.append(character);
        }
        return result.append('"').toString();
    }

    @Override public void enterStringCollation(AppParser.StringCollationContext ctx) {
        if (!getAntlrFile().getName().endsWith(".app")) {
            logSppError(ctx, "Collation must be declared in APP.");
            return;
        }
        StringCollation collation = switch (ctx.sequence.getText()) {
            case "binary" -> StringCollation.BINARY;
            case "ebcdic" -> StringCollation.EBCDIC;
            default -> null;
        };
        if (collation == null) logSppError(ctx, "Collation requires binary or ebcdic.");
        else if (getCurrentRuleBlock().getStringCollation() != null) logSppError(ctx, "Duplicate collation declaration.");
        else getCurrentRuleBlock().setStringCollation(collation);
    }
    @Override public void exitStringCollation(AppParser.StringCollationContext ctx) { }

    @Override public void enterBlankPolicy(AppParser.BlankPolicyContext ctx) {
        String target = ctx.qualifiedName() == null ? "" : ctx.qualifiedName().getText();
        try {
            var policy = new com.servpp.lang.models.app.BlankPolicy(
                    ctx.reads.stream().map(form -> form.getText()).collect(java.util.stream.Collectors.toSet()),
                    ctx.written.getText(), ctx.keyMark != null);
            if (getCurrentRuleBlock().getBlankPolicies().putIfAbsent(target, policy) != null)
                logSppError(ctx, "Duplicate blank policy for " + (target.isEmpty() ? "deployment" : target));
        } catch (IllegalArgumentException invalid) { logSppError(ctx, invalid.getMessage()); }
    }
    @Override public void exitBlankPolicy(AppParser.BlankPolicyContext ctx) { }
    @Override public void enterBlankForm(AppParser.BlankFormContext ctx) { }
    @Override public void exitBlankForm(AppParser.BlankFormContext ctx) { }

    @Override public void enterPropertyTrackingPolicy(AppParser.PropertyTrackingPolicyContext ctx) {
        try { getCurrentRuleBlock().setPropertyTracking(Boolean.parseBoolean(ctx.BooleanLiteral().getText())); }
        catch (IllegalArgumentException failure) { logSppError(ctx, failure.getMessage()); }
    }
    @Override public void exitPropertyTrackingPolicy(AppParser.PropertyTrackingPolicyContext ctx) { }
    @Override public void enterSystemServices(AppParser.SystemServicesContext ctx) { }
    @Override public void exitSystemServices(AppParser.SystemServicesContext ctx) { }
    @Override public void enterSystemServiceSwitch(AppParser.SystemServiceSwitchContext ctx) {
        try { getCurrentRuleBlock().setSystemServiceEnabled(ctx.getChild(0).getText(), Boolean.parseBoolean(ctx.BooleanLiteral().getText())); }
        catch (IllegalArgumentException failure) { logSppError(ctx, failure.getMessage()); }
    }
    @Override public void exitSystemServiceSwitch(AppParser.SystemServiceSwitchContext ctx) { }
    private com.servpp.lang.models.app.DeploymentEnvironment currentEnvironment;
    private String currentApplication;
    @Override public void enterTransactionMode(AppParser.TransactionModeContext ctx) { }
    @Override public void exitTransactionMode(AppParser.TransactionModeContext ctx) { }
    @Override public void enterTransactionPolicy(AppParser.TransactionPolicyContext ctx) {
        if (ctx.Identifier() == null) return;
        String mode = ctx.transactionMode() == null ? ctx.getChild(3).getText().toUpperCase(java.util.Locale.ROOT)
                : normalizeConfigValue(ctx.transactionMode().getText());
        if (!java.util.Set.of("LOCAL", "XA", "SEATA_AT", "SAGA", "AT").contains(mode)) {
            logSppError(ctx, "Unknown transaction mode " + mode + "; use LOCAL, XA, SEATA_AT or SAGA."); return;
        }
        String resource = ctx.Identifier().getText();
        try {
            if (currentEnvironment != null) currentEnvironment.transactions(mode, resource);
            else {
                if (getCurrentRuleBlock().hasTransactionPolicy()) logSppError(ctx, "Duplicate transactions policy");
                getCurrentRuleBlock().setDefaultUpdateTransaction(mode, resource);
            }
        } catch (IllegalArgumentException failure) { logSppError(ctx, failure.getMessage()); }
    }
    @Override public void exitTransactionPolicy(AppParser.TransactionPolicyContext ctx) { }
    @Override public void enterOrdinaryUpdateScheduling(AppParser.OrdinaryUpdateSchedulingContext ctx) { }
    @Override public void exitOrdinaryUpdateScheduling(AppParser.OrdinaryUpdateSchedulingContext ctx) {
        String value = ctx.Identifier().getText();
        if (!java.util.Set.of("SERIAL", "PARALLEL").contains(value)) {
            logSppError(ctx, "ordinaryUpdates requires SERIAL or PARALLEL"); return;
        }
        try {
            if (currentEnvironment != null) currentEnvironment.ordinaryUpdates(value);
            else getCurrentRuleBlock().setOrdinaryUpdates(value);
        } catch (IllegalArgumentException failure) { logSppError(ctx, failure.getMessage()); }
    }
    @Override public void enterApplicationDeployment(AppParser.ApplicationDeploymentContext ctx) {
        currentApplication = ctx.Identifier().getText();
        if (getCurrentRuleBlock().getDeploymentEnvironments().putIfAbsent(currentApplication, new java.util.LinkedHashMap<>()) != null)
            logSppError(ctx, "Duplicate application " + currentApplication);
        if (ctx.deploymentEnvironment().isEmpty()) getCurrentRuleBlock().getApplicationDeployments().put(currentApplication, new java.util.ArrayList<>());
    }
    @Override public void enterDeployDomain(AppParser.DeployDomainContext ctx) {
        if (currentEnvironment == null) {
            var domains = getCurrentRuleBlock().getApplicationDeployments().get(currentApplication);
            if (domains == null) logSppError(ctx, "Put deploy declarations inside an environment when using environment profiles");
            else domains.add(ctx.Identifier().getText());
        }
        else currentEnvironment.getDomains().add(ctx.Identifier().getText());
    }
    @Override public void exitDeployDomain(AppParser.DeployDomainContext ctx) { }
    @Override public void enterDeploymentEnvironment(AppParser.DeploymentEnvironmentContext ctx) {
        currentEnvironment = new com.servpp.lang.models.app.DeploymentEnvironment(ctx.Identifier().getText());
        if (getCurrentRuleBlock().getDeploymentEnvironments().get(currentApplication).putIfAbsent(currentEnvironment.getName(), currentEnvironment) != null)
            logSppError(ctx, "Duplicate deployment environment " + currentEnvironment.getName());
    }
    @Override public void exitDeploymentEnvironment(AppParser.DeploymentEnvironmentContext ctx) { currentEnvironment = null; }
    @Override public void enterDeploymentQuantum(AppParser.DeploymentQuantumContext ctx) {
        try { currentEnvironment.quantum(ctx.Identifier(0).getText(), ctx.Identifier(1).getText(),
                ctx.strategy == null ? null : ctx.strategy.getText()); }
        catch (IllegalArgumentException failure) { logSppError(ctx, failure.getMessage()); }
    }
    @Override public void exitDeploymentQuantum(AppParser.DeploymentQuantumContext ctx) { }
    @Override public void enterPhyEnvironment(AppParser.PhyEnvironmentContext ctx) { }
    @Override public void exitPhyEnvironment(AppParser.PhyEnvironmentContext ctx) { }
    @Override public void enterPhySharedEnvironment(AppParser.PhySharedEnvironmentContext ctx) { }
    @Override public void exitPhySharedEnvironment(AppParser.PhySharedEnvironmentContext ctx) { }
    @Override public void enterPhyInherits(AppParser.PhyInheritsContext ctx) { }
    @Override public void exitPhyInherits(AppParser.PhyInheritsContext ctx) { }
    @Override public void exitApplicationDeployment(AppParser.ApplicationDeploymentContext ctx) { }
    @Override public void enterRolePlay(AppParser.RolePlayContext ctx) {
        var fields = new java.util.LinkedHashMap<String, String>();
        var targets = new java.util.HashSet<String>();
        var tables = new java.util.LinkedHashMap<String, java.util.Map<String, java.util.List<String>>>();
        for (var field : ctx.rolePlayField()) {
            String source = field.consumer.getText();
            String target = field.provider.getText();
            if (!field.playCodeEntry().isEmpty()) {
                var table = new java.util.LinkedHashMap<String, java.util.List<String>>();
                for (var entry : field.playCodeEntry()) {
                    String member = entry.member.getText();
                    var codes = entry.StringLiteral().stream()
                            .map(token -> org.apache.commons.lang3.StringEscapeUtils.unescapeJava(normalizeConfigValue(token.getText()))).toList();
                    table.computeIfAbsent(member, ignored -> new java.util.ArrayList<>()).addAll(codes);
                }
                table.replaceAll((member, codes) -> java.util.List.copyOf(codes));
                tables.put(source, java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(table)));
            }
            if (fields.putIfAbsent(source, target) != null || !targets.add(target))
                logSppError(field, "Duplicate APP play field mapping " + source + " = " + target);
        }
        var play = new com.servpp.lang.models.app.RolePlay(
                ctx.role.getText(), ctx.providerDomain.getText(), ctx.providerType.getText(), fields, tables);
        getCurrentRuleBlock().getRolePlays().add(
                com.servpp.lang.models.DeploymentEnvironmentPlanner.inheritPlayFields(getSppDomian(), play, message -> logSppError(ctx, message)));
    }
    @Override public void enterPlayCodeEntry(AppParser.PlayCodeEntryContext ctx) { }
    @Override public void exitPlayCodeEntry(AppParser.PlayCodeEntryContext ctx) { }
    @Override public void exitRolePlay(AppParser.RolePlayContext ctx) { }
    @Override public void enterRolePlayField(AppParser.RolePlayFieldContext ctx) { }
    @Override public void exitRolePlayField(AppParser.RolePlayFieldContext ctx) { }

    @Override public void exitLocalServiceBinding(AppParser.LocalServiceBindingContext ctx) { }
    @Override public void enterLocalParticipantBinding(AppParser.LocalParticipantBindingContext ctx) { }
    @Override public void exitLocalParticipantBinding(AppParser.LocalParticipantBindingContext ctx) { }

    @Override public void enterLocalServiceBinding(AppParser.LocalServiceBindingContext ctx) {
        var binding = new com.servpp.lang.models.app.LocalServiceBinding(ctx.Identifier().getText(), ctx.qualifiedName().getText());
        binding.setRoleBinding(ctx.localParticipantBinding().isEmpty());
        for (var participant : ctx.localParticipantBinding()) {
            int index = Integer.parseInt(participant.IntegerLiteral().getText());
            var facts = new java.util.ArrayList<String>();
            var keys = new java.util.ArrayList<String>();
            boolean identity = false;
            for (int child = 0; child < participant.getChildCount(); child++) {
                var node = participant.getChild(child);
                if ("identity".equals(node.getText())) identity = true;
                if (identity && node instanceof AppParser.QualifiedNameContext) keys.add(node.getText());
                else if (!identity && node instanceof org.antlr.v4.runtime.tree.TerminalNode terminal && terminal.getSymbol().getType() == AppParser.Identifier)
                    facts.add(node.getText());
            }
            binding.getParticipantIdentities().put(index, java.util.List.copyOf(keys));
            if (participant.getText().endsWith("existing;")) binding.getExistingCollections().add(index);
            if (binding.getParticipantFacts().putIfAbsent(index, facts) != null)
                logSppError(participant.getStart().getLine(), participant.getStart().getCharPositionInLine(), "Duplicate binding participant " + index);
        }
        getCurrentRuleBlock().getLocalServiceBindings().add(binding);
    }

    @Override public void enterRequestPolicy(AppParser.RequestPolicyContext ctx) {}
    @Override public void enterRequestDuration(AppParser.RequestDurationContext ctx) {}
    @Override public void exitRequestDuration(AppParser.RequestDurationContext ctx) {}
    @Override public void exitRequestPolicy(AppParser.RequestPolicyContext ctx) {
        for (int i = 2; i < ctx.getChildCount() - 1;) {
            boolean retention = "idempotency".equals(ctx.getChild(i).getText());
            String key = retention ? "requestIdempotencyRetention" : "requestDuplicateWindow";
            var declaration = (AppParser.RequestDurationContext) ctx.getChild(i + (retention ? 2 : 1));
            try {
                String value = RequestDuration.value(declaration);
                if (getCurrentRuleBlock().getRequestPolicies().putIfAbsent(key, value) != null)
                    logSppError(ctx.getStart().getLine(), ctx.getStart().getCharPositionInLine(), "Duplicate APP request policy " + key);
            } catch (RuntimeException failure) {
                logSppError(ctx.getStart().getLine(), ctx.getStart().getCharPositionInLine(), "APP request policy requires a positive duration with a supported unit (or a legacy positive ISO-8601 duration): " + declaration.getText());
            }
            i += retention ? 4 : 3;
        }
    }
    @Override public void enterWeb(AppParser.WebContext ctx) {}
    @Override public void exitWeb(AppParser.WebContext ctx) {}
    @Override public void enterWebEntry(AppParser.WebEntryContext ctx) {
        String action = ctx.Identifier(0).getText();
        if (ctx.StringLiteral() != null) {
            // web { extension "a.b.WebEndpoints"; }: an endpoint class the generated application registers by a typed call.
            if ("extension".equals(action)) getCurrentRuleBlock().getWebExtensionClasses().add(normalizeConfigValue(ctx.StringLiteral().getText()));
            else getCurrentRuleBlock().getInvalidWebActions().add(action);
            return;
        }
        String name = ctx.Identifier(1).getText();
        if ("expose".equals(action)) getCurrentRuleBlock().getWebServiceNames().add(name);
        else if ("start".equals(action)) getCurrentRuleBlock().getWebStartupNames().add(name);
        else getCurrentRuleBlock().getInvalidWebActions().add(action);
    }
    @Override public void exitWebEntry(AppParser.WebEntryContext ctx) {}

    @Override
    public void enterExamples(AppParser.ExamplesContext ctx) {}
    @Override
    public void exitExamples(AppParser.ExamplesContext ctx) {}
    @Override
    public void enterExampleRun(AppParser.ExampleRunContext ctx) {
        if (!"run".equals(ctx.exampleAction().getText())) {
            logSppError(ctx.getStart().getLine(), ctx.getStart().getCharPositionInLine(), "APP example action must be run.");
        }
        getCurrentRuleBlock().getExampleServiceNames().add(ctx.Identifier().getText());
        if (ctx.exampleJdbcFault() != null) {
            var jdbc = ctx.exampleJdbcFault();
            if (!"jdbcFault".equals(jdbc.jdbcFaultAction().getText())) {
                logSppError(jdbc.getStart().getLine(), jdbc.getStart().getCharPositionInLine(), "APP example modifier must be jdbcFault.");
            }
            getCurrentRuleBlock().getExampleJdbcFaults().put(ctx.Identifier().getText(),
                new com.servpp.lang.models.app.ExampleJdbcFault(jdbc.Identifier().getText(), jdbc.jdbcFaultPoint().getText()));
        }
        if (ctx.exampleRestart() != null) {
            var restart = ctx.exampleRestart();
            if (!"restart".equals(restart.restartAction().getText())) {
                logSppError(restart.getStart().getLine(), restart.getStart().getCharPositionInLine(), "APP example modifier must be restart.");
            }
            getCurrentRuleBlock().getExampleRestarts().put(ctx.Identifier().getText(),
                new com.servpp.lang.models.app.ExampleRestart(restart.Identifier().getText(),
                    restart.qualifiedName() != null ? restart.qualifiedName().getText() : normalizeConfigValue(restart.StringLiteral().getText())));
        }
        if (ctx.exampleBarrier() != null) {
            var barrier = ctx.exampleBarrier();
            if (!"barrier".equals(barrier.barrierAction().getText())) {
                logSppError(barrier.getStart().getLine(), barrier.getStart().getCharPositionInLine(), "APP example modifier must be barrier.");
            }
            int parties;
            try { parties = Integer.parseInt(barrier.IntegerLiteral().getText()); }
            catch (NumberFormatException invalid) { parties = -1; }
            getCurrentRuleBlock().getExampleBarriers().put(ctx.Identifier().getText(),
                new com.servpp.lang.models.app.ExampleBarrier(barrier.Identifier().getText(), parties));
        }
        if (ctx.exampleFault() != null) {
            var fault = ctx.exampleFault();
            if (!"fault".equals(fault.faultAction().getText())) {
                logSppError(fault.getStart().getLine(), fault.getStart().getCharPositionInLine(), "APP example modifier must be fault.");
            }
            int times = 1;
            if (fault.faultRepetition() != null) {
                if (!"times".equals(fault.faultRepetition().Identifier().getText())) {
                    logSppError(fault.getStart().getLine(), fault.getStart().getCharPositionInLine(), "APP example fault repetition must use times.");
                }
                try { times = Integer.parseInt(fault.faultRepetition().IntegerLiteral().getText()); }
                catch (NumberFormatException invalid) { times = -1; }
            }
            getCurrentRuleBlock().getExampleFaults().put(ctx.Identifier().getText(),
                    new com.servpp.lang.models.app.ExampleFault(fault.Identifier(0).getText(), fault.faultTiming().getText(),
                        times, fault.Identifier().size() > 1 ? fault.Identifier(1).getText() : null));
        }
    }
    @Override
    public void exitExampleRun(AppParser.ExampleRunContext ctx) {}
    @Override
    public void enterExampleAction(AppParser.ExampleActionContext ctx) {}
    @Override
    public void exitExampleAction(AppParser.ExampleActionContext ctx) {}

    @Override public void enterExampleFault(AppParser.ExampleFaultContext ctx) {}
    @Override public void exitExampleFault(AppParser.ExampleFaultContext ctx) {}
    @Override public void enterFaultRepetition(AppParser.FaultRepetitionContext ctx) {}
    @Override public void exitFaultRepetition(AppParser.FaultRepetitionContext ctx) {}
    @Override public void enterFaultAction(AppParser.FaultActionContext ctx) {}
    @Override public void exitFaultAction(AppParser.FaultActionContext ctx) {}
    @Override public void enterFaultTiming(AppParser.FaultTimingContext ctx) {}
    @Override public void exitFaultTiming(AppParser.FaultTimingContext ctx) {}
    @Override public void enterExampleBarrier(AppParser.ExampleBarrierContext ctx) {}
    @Override public void exitExampleBarrier(AppParser.ExampleBarrierContext ctx) {}
    @Override public void enterBarrierAction(AppParser.BarrierActionContext ctx) {}
    @Override public void exitBarrierAction(AppParser.BarrierActionContext ctx) {}
    @Override public void enterExampleRestart(AppParser.ExampleRestartContext ctx) {}
    @Override public void exitExampleRestart(AppParser.ExampleRestartContext ctx) {}
    @Override public void enterRestartAction(AppParser.RestartActionContext ctx) {}
    @Override public void exitRestartAction(AppParser.RestartActionContext ctx) {}
    @Override public void enterExampleJdbcFault(AppParser.ExampleJdbcFaultContext ctx) {}
    @Override public void exitExampleJdbcFault(AppParser.ExampleJdbcFaultContext ctx) {}
    @Override public void enterJdbcFaultAction(AppParser.JdbcFaultActionContext ctx) {}
    @Override public void exitJdbcFaultAction(AppParser.JdbcFaultActionContext ctx) {}
    @Override public void enterJdbcFaultPoint(AppParser.JdbcFaultPointContext ctx) {}
    @Override public void exitJdbcFaultPoint(AppParser.JdbcFaultPointContext ctx) {}

    @Override
    public void exitMapParameterIdentifier(AppParser.MapParameterIdentifierContext ctx) {

    }

    @Override
    public void enterQualifiedName(AppParser.QualifiedNameContext ctx) {

    }

    @Override
    public void exitQualifiedName(AppParser.QualifiedNameContext ctx) {

    }

    @Override
    public void exitRemoteBody(AppParser.RemoteBodyContext ctx) {

    }

    @Override
    public void enterDefaultValue(AppParser.DefaultValueContext ctx) {

    }

    @Override
    public void exitDefaultValue(AppParser.DefaultValueContext ctx) {

    }

    @Override
    public void exitTransModifier(AppParser.TransModifierContext ctx) {

    }

    @Override
    public void exitPrecision(AppParser.PrecisionContext ctx) {

    }

    @Override
    public void exitHeaderFieldDefine(AppParser.HeaderFieldDefineContext ctx) {

    }

    @Override
    public void enterProgram(AppParser.ProgramContext ctx) {

    }

    @Override
    public void exitProgram(AppParser.ProgramContext ctx) {

    }

    @Override
    public void exitLocalBody(AppParser.LocalBodyContext ctx) {

    }

    @Override
    public void exitHeaderFieldDefineIdentifier(AppParser.HeaderFieldDefineIdentifierContext ctx) {

    }

    @Override
    public void exitPrimaryQualified(AppParser.PrimaryQualifiedContext ctx) {

    }

    @Override
    public void exitExtendsHeaders(AppParser.ExtendsHeadersContext ctx) {

    }

    @Override
    public void exitSqlTypePrimitiveType(AppParser.SqlTypePrimitiveTypeContext ctx) {

    }

    @Override
    public void exitAsycnModifier(AppParser.AsycnModifierContext ctx) {

    }

    @Override
    public void enterServiceDomain(AppParser.ServiceDomainContext ctx) {

    }

    @Override
    public void exitServiceDomain(AppParser.ServiceDomainContext ctx) {

    }

    @Override
    public void enterServiceStatement(AppParser.ServiceStatementContext ctx) {

    }

    @Override
    public void exitServiceStatement(AppParser.ServiceStatementContext ctx) {

    }

    // A keyword used as a name is lifted into its parent when parsed (flattenKeyword), so these never fire.
    @Override
    public void enterNameKeyword(AppParser.NameKeywordContext ctx) { }

    @Override
    public void exitNameKeyword(AppParser.NameKeywordContext ctx) { }

    @Override
    public void enterDomainName(AppParser.DomainNameContext ctx) {

    }

    @Override
    public void exitDomainName(AppParser.DomainNameContext ctx) {

    }

    @Override
    public void enterMapParameters(AppParser.MapParametersContext ctx) {

    }

    @Override
    public void exitMapParameters(AppParser.MapParametersContext ctx) {

    }

    @Override
    public void exitHeader(AppParser.HeaderContext ctx) {

    }

    @Override
    public void exitHeaderFieldModifierNotNull(AppParser.HeaderFieldModifierNotNullContext ctx) {

    }

    @Override
    public void enterPrimary(AppParser.PrimaryContext ctx) {

    }

    @Override
    public void exitPrimary(AppParser.PrimaryContext ctx) {

    }

    @Override
    public void exitHeaderFieldModifierUnique(AppParser.HeaderFieldModifierUniqueContext ctx) {

    }

    @Override
    public void exitOutParameter(AppParser.OutParameterContext ctx) {

    }

    @Override
    public void enterRuleBlock(AppParser.RuleBlockContext ctx) {

    }

    @Override
    public void exitRuleBlock(AppParser.RuleBlockContext ctx) {

    }

    @Override
    public void exitInParameter(AppParser.InParameterContext ctx) {

    }

    @Override
    public void exitScale(AppParser.ScaleContext ctx) {

    }

    @Override
    public void enterLiteral(AppParser.LiteralContext ctx) {

    }

    @Override
    public void exitLiteral(AppParser.LiteralContext ctx) {

    }

    @Override
    public void enterSqlTypeLength(AppParser.SqlTypeLengthContext ctx) {

    }

    @Override
    public void exitSqlTypeLength(AppParser.SqlTypeLengthContext ctx) {

    }

    @Override
    public void enterPrimaryExpr(AppParser.PrimaryExprContext ctx) {

    }

    @Override
    public void exitPrimaryExpr(AppParser.PrimaryExprContext ctx) {

    }

    @Override
    public void exitMapItem(AppParser.MapItemContext ctx) {

    }

    @Override
    public void exitScope(AppParser.ScopeContext ctx) {

    }

    @Override
    public void exitOverride(AppParser.OverrideContext ctx) {

    }

    @Override
    public void exitMap(AppParser.MapContext ctx) {

    }

    @Override
    public void enterPrimitiveType(AppParser.PrimitiveTypeContext ctx) {

    }

    @Override
    public void exitPrimitiveType(AppParser.PrimitiveTypeContext ctx) {

    }

    @Override
    public void enterNumberType(AppParser.NumberTypeContext ctx) {

    }

    @Override
    public void exitNumberType(AppParser.NumberTypeContext ctx) {

    }

    @Override
    public void enterScopeDefine(AppParser.ScopeDefineContext ctx) {

    }

    @Override
    public void exitScopeDefine(AppParser.ScopeDefineContext ctx) {

    }

    @Override
    public void enterPrimExpr(AppParser.PrimExprContext ctx) {

    }

    @Override
    public void exitPrimExpr(AppParser.PrimExprContext ctx) {

    }

    @Override
    public void enterTransactionModifier(AppParser.TransactionModifierContext ctx) {

    }

    @Override
    public void exitTransactionModifier(AppParser.TransactionModifierContext ctx) {

    }

    @Override
    public void exitDefaultValueliteral(AppParser.DefaultValueliteralContext ctx) {

    }

    @Override
    public void enterServiceBody(AppParser.ServiceBodyContext ctx) {

    }

    @Override
    public void exitServiceBody(AppParser.ServiceBodyContext ctx) {

    }

    @Override
    public void exitScopeItem(AppParser.ScopeItemContext ctx) {

    }

    @Override
    public void enterSqlType(AppParser.SqlTypeContext ctx) {

    }

    @Override
    public void exitSqlType(AppParser.SqlTypeContext ctx) {

    }

    @Override
    public void exitService(AppParser.ServiceContext ctx) {

    }

    @Override
    public void enterScopeParameter(AppParser.ScopeParameterContext ctx) {

    }

    @Override
    public void exitScopeParameter(AppParser.ScopeParameterContext ctx) {

    }

    @Override
    public void exitScopeItemIdentifier(AppParser.ScopeItemIdentifierContext ctx) {

    }

    @Override
    public void exitHeaderFieldDefinePrimitiveType(AppParser.HeaderFieldDefinePrimitiveTypeContext ctx) {

    }

    @Override
    public void enterSnapshotModifier(AppParser.SnapshotModifierContext ctx) {

    }

    @Override
    public void exitSnapshotModifier(AppParser.SnapshotModifierContext ctx) {

    }

    @Override
    public void enterSnapshotTiming(AppParser.SnapshotTimingContext ctx) {

    }

    @Override
    public void exitSnapshotTiming(AppParser.SnapshotTimingContext ctx) {

    }

    @Override
    public void exitCurrentSnapshotTarget(AppParser.CurrentSnapshotTargetContext ctx) {

    }

    @Override
    public void exitTransactionSnapshotTarget(AppParser.TransactionSnapshotTargetContext ctx) {

    }

    @Override
    public void exitInferredSnapshotTarget(AppParser.InferredSnapshotTargetContext ctx) {

    }

    @Override
    public void exitInferredSnapshotByTypeTarget(AppParser.InferredSnapshotByTypeTargetContext ctx) {

    }

    @Override
    public void exitInferredSnapshotByIndexTarget(AppParser.InferredSnapshotByIndexTargetContext ctx) {

    }

    @Override
    public void visitTerminal(TerminalNode terminalNode) {

    }

    @Override
    public void visitErrorNode(ErrorNode errorNode) {

    }

    @Override
    public void enterEveryRule(ParserRuleContext parserRuleContext) {

    }

    @Override
    public void exitEveryRule(ParserRuleContext parserRuleContext) {

    }
}
