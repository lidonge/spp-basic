package com.servpp.lang.models;

import com.servpp.lang.general.IConstance.ServiceType;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.lint.RepairDiagnostic;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.expr.NumericJavaRenderer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Resolves scenario read operands once the APP identity and call arguments are known. */
final class ReadKeyBindings {
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\\\\\|\\\\u([0-9a-fA-F]{4})");

    private ReadKeyBindings() { }

    static void bind(SppDomain domain, SppService owner, SppServiceCall call, List<String> errors, boolean deployment) {
        call.getBoundReadKeys().clear();
        call.getUniquePredicatePaths().clear();
        var service = call.getCallee();
        String label = "Scenario " + owner.getFuncName() + " by read binding";
        if (service == null || service instanceof SppScenario || service.getServiceType() != ServiceType.query) {
            errors.add(label + " requires a keyed query");
            return;
        }
        label += " for " + service.getFuncName();
        if (call.isUniqueRead()) {
            if (service.getImplicitCrudTarget() == null) {
                errors.add(label + ": unique requires a scalar find by read");
                return;
            }
            if (call.getUniqueCodeName() != null) {
                String[] code = call.getUniqueCodeName().split("\\.", 2);
                var member = code.length == 2 && domain.getSppClass(code[0]) instanceof SppEnum enumeration
                        ? enumeration.getItems().stream().filter(item -> item.getName().equals(code[1])).findFirst().orElse(null)
                        : null;
                if (member == null) errors.add(label + ": else requires a scalar enum member");
                else call.setUniqueCodeJava(com.servpp.lang.models.app.expr.EnumValue.javaLiteral(member.getWireValue()));
            }
        }
        if (!deployment) {
            var source = domain.sourceOf(owner);
            var location = source == null ? new RepairDiagnostic.Location("", 0, 0)
                    : new RepairDiagnostic.Location(source.file(), source.line(), source.column());
            String message = label + ": APP key validation is deferred to check --stage full or build.";
            if (CompilerDiagnostics.observed()) CompilerDiagnostics.info("SPP_READ_KEYS_DEFERRED", location, message);
            else new org.apache.maven.plugin.logging.SystemStreamLog().info("[SPP_READ_KEYS_DEFERRED] " + message);
            return;
        }
        var formals = service.getServiceBody().getSppLocalVarList();
        if (formals.size() != call.getSppParameterList().size()) return;
        var conditions = formals.stream().filter(SppLocalVar::isQueryKey).toList();
        if (conditions.isEmpty()) {
            var scope = service.getScopeItem();
            var indexes = scope == null ? List.<Integer>of() : scope.getRepositoryHydrationRules().stream()
                    .flatMap(rule -> rule.keyTargets().stream()).filter(key -> !key.isConstant()).map(key -> key.argumentIndex()).distinct().toList();
            if (indexes.size() == 1 && indexes.get(0) >= 0 && indexes.get(0) < formals.size())
                conditions = List.of(formals.get(indexes.get(0)));
            else if (indexes.isEmpty() && formals.size() == 1) conditions = formals;
        }
        if (conditions.size() != 1 || conditions.get(0).getArrayDimension() != 0
                || !(conditions.get(0).getType() instanceof SppClass type)) {
            errors.add(label + " requires a unique scalar key participant");
            return;
        }
        var actual = call.getSppParameterList().get(formals.indexOf(conditions.get(0)));
        if (actual.getType() instanceof SppClass actualType
                && SharedPlayerBinding.resolve(domain, actualType, type) != null) type = actualType;
        var primary = readKeys(domain, type, label, errors);
        if (primary.isEmpty()) return;
        var keys = new LinkedHashSet<>(primary);
        if (call.isUniqueRead() && !DeploymentEnvironmentPlanner.isAppPlayedRole(domain, type))
            type.getSppFieldList().stream().filter(field -> field.getArrayDimension() == 0
                    && (field.getType().getType() == null || field.getType() instanceof SppEnum)).map(SppField::getName).forEach(keys::add);
        Map<String, Source> sources = new HashMap<>();
        for (var key : call.getReadKeys()) {
            collectSources(domain, owner, call, type, actual.getName(), List.copyOf(keys), call.isUniqueRead(), key, sources, label, errors);
        }
        if (call.isUniqueRead()) {
            call.setPrimaryKeyCovered(sources.keySet().containsAll(primary));
            if (DeploymentEnvironmentPlanner.isAppPlayedRole(domain, type) && !call.isPrimaryKeyCovered())
                errors.add(label + ": APP play requires a complete primary key");
            keys.retainAll(sources.keySet());
            call.getUniquePredicatePaths().addAll(keys);
            if (call.isPrimaryKeyCovered()) call.getUniquePredicatePaths().removeAll(primary);
        }
        for (String path : keys) {
            var field = scalarField(type, path);
            var source = sources.get(path);
            if (source == null) {
                errors.add(label + " has a missing source for " + path);
                continue;
            }
            if (field == null) {
                errors.add(label + " requires a writable APP primary-key field: " + path);
                continue;
            }
            if (!compatible(field, source, path, label, errors)) continue;
            var parents = new ArrayList<SppServiceCall.ReadKeyParent>();
            String target = actual.getName();
            SppClass current = type;
            String[] parts = path.split("\\.");
            for (int member = 0; member < parts.length - 1; member++) {
                current = (SppClass) current.getField(parts[member]).getType();
                target += "." + parts[member];
                parents.add(new SppServiceCall.ReadKeyParent(target, current.getName(), current));
            }
            String javaValue = source.java();
            if ("BLANK".equals(javaValue)) {
                try { javaValue = com.servpp.lang.models.app.BlankPolicy.writeJava(domain, field, null); }
                catch (IllegalArgumentException invalid) { errors.add(label + " " + invalid.getMessage()); continue; }
            }
            call.getBoundReadKeys().add(new SppServiceCall.BoundReadKey(actual.getName() + "." + path,
                    field, source.field(), javaValue, source.path(), List.copyOf(parents), "BLANK".equals(source.java())));
        }
    }

    private static List<String> readKeys(SppDomain domain, SppClass target, String label, List<String> errors) {
        if (DeploymentEnvironmentPlanner.isAppPlayedRole(domain, target)) {
            List<String> keys = List.of();
            var project = domain.getProject();
            for (var play : DeploymentEnvironmentPlanner.plays(domain, target)) {
                var provider = project == null ? null : project.getDomain(play.providerDomain());
                var performer = provider == null ? null : provider.getSppClass(play.providerType());
                var alternative = performer instanceof SppClass type
                        ? DeploymentEnvironmentPlanner.playKeys(provider, type, play) : List.<String>of();
                if (alternative.isEmpty()) {
                    errors.add(label + " requires APP primary-key fields");
                    return List.of();
                }
                // The provider query keeps its own key order. The scenario only binds consumer fields.
                if (keys.isEmpty()) keys = alternative;
                else if (!Set.copyOf(keys).equals(Set.copyOf(alternative))) {
                    errors.add(label + " requires the same primary-key fields for every APP play binding");
                    return List.of();
                }
            }
            return keys;
        }
        var keys = ParticipantRoleBindings.primaryKeys(domain, target);
        if (keys.isEmpty()) {
            var player = SharedPlayerBinding.player(domain, target);
            var binding = SharedPlayerBinding.resolve(domain, target, player);
            if (binding != null) keys = ParticipantRoleBindings.primaryKeys(domain, player).stream()
                    .map(path -> SharedPlayerBinding.sourcePath(binding.fields(), path))
                    .filter(java.util.Objects::nonNull).toList();
        }
        if (keys.isEmpty()) errors.add(label + " requires APP primary-key fields");
        return keys;
    }

    private static void collectSources(SppDomain domain, SppService owner, SppServiceCall call, SppClass target, String targetName,
                                       List<String> keys, boolean unique, SppServiceCall.ReadKey binding, Map<String, Source> sources,
                                       String label, List<String> errors) {
        String[] parts = binding.path().split("\\.", 2);
        String qualifier = parts[0];
        boolean constant = binding.constant() != null;
        var participants = owner.getServiceBody().getSppLocalVarList();
        var matches = participants.stream().filter(var -> var.getName().equals(qualifier)).toList();
        // A scenario loop variable names the current element: findItemAccount by slot.
        var loop = LoopBlock.declaring(call, qualifier);
        if (matches.isEmpty() && loop != null && loop.getElement() != null) matches = List.of(loop.getElement());
        if (matches.isEmpty()) matches = participants.stream()
                .filter(var -> var.getType().getName().equals(qualifier)).toList();
        var participant = matches.size() == 1 ? matches.get(0) : null;
        if (constant && parts.length != 2) {
            errors.add(label + " requires a qualified field for constant: " + binding.path());
            return;
        }
        Source value = constant ? constantSource(domain, binding) : null;
        if (constant && value == null) {
            errors.add(label + " has an unknown constant: " + binding.constant());
            return;
        }
        // The left of `=` names a column of the result: the receiver, its type, or a type the receiver is taken from
        // (`findX(receiver) by .., Entity.field = CONST;`) unless a scenario participant has that name or type.
        var named = namedClass(domain, qualifier);
        if (constant && (qualifier.equals(targetName) || qualifier.equals(target.getName())
                || named != null && named == domain.getSppClass(target.getName()))) {
            if (keys.contains(parts[1])) addSource(parts[1], value, sources, label, errors);
            else errors.add(label + (unique ? " constant does not bind a scalar field: " : " constant does not bind a primary-key field: ") + binding.path());
            return;
        }
        SppClass performer = null;
        if (participant != null && participant.getArrayDimension() == 0 && participant.getType() instanceof SppClass cls) {
            performer = cls;
        } else if (constant && matches.isEmpty() && named instanceof SppClass cls) {
            performer = cls;
        }
        if (performer == null) {
            errors.add(label + " has an unknown or ambiguous scalar participant: " + qualifier);
            return;
        }
        var chains = takeChains(domain, target, performer, new HashSet<>());
        // A source role can also supply a declared take mapping back to its stored performer.
        var reverse = unique && chains.isEmpty() ? takeChains(domain, performer, target, new HashSet<>())
                : List.<List<TakeStep>>of();
        var shared = SharedPlayerBinding.resolve(domain, performer, target);
        if (target == performer) chains = List.of(List.of());
        // A source role is read through the role or player a take names, translated to its own fact names.
        Map<List<TakeStep>, Map<String, String>> toSource = new java.util.IdentityHashMap<>();
        for (var chain : chains) {
            if (chain.isEmpty()) continue;
            var end = chain.get(chain.size() - 1).performer();
            if (ParticipantRoleBindings.identity(domain, end).equals(ParticipantRoleBindings.identity(domain, performer))) continue;
            var view = SharedPlayerBinding.resolve(domain, performer, end);
            if (view != null) toSource.put(chain, view.fields());
        }
        if (chains.isEmpty() && reverse.isEmpty() && shared == null) {
            errors.add(label + " participant " + qualifier + " has no take relation to " + target.getName());
            return;
        }
        boolean mapped = false;
        for (String key : keys) {
            Set<String> fields = new LinkedHashSet<>();
            for (var chain : chains) {
                String field = mappedPath(domain, chain, key, unique);
                if (field != null && toSource.containsKey(chain)) field = toSource.get(chain).get(field);
                if (field != null && scalarField(performer, field) != null
                        && (!constant || field.equals(parts[1]))) fields.add(field);
            }
            if (shared != null && chains.isEmpty()) {
                String source = SharedPlayerBinding.sourcePath(shared.fields(), key);
                if (source != null && scalarField(performer, source) != null
                        && (!constant || source.equals(parts[1]))) fields.add(source);
            }
            for (var chain : reverse) {
                for (var roleField : performer.getSppFieldList()) {
                    String field = roleField.getName();
                    if (constant && !field.equals(parts[1])) continue;
                    if (key.equals(mappedPath(domain, chain, field, true))) fields.add(roleField.getName());
                }
            }
            for (String field : fields) {
                mapped = true;
                var sourceField = scalarField(performer, field);
                if (constant) {
                    var targetField = scalarField(target, key);
                    var declared = new Source(sourceField.getType().getName(), null, sourceField, null, null);
                    if (compatible(sourceField, value, binding.path(), label, errors)
                            && targetField != null && compatible(targetField, declared, key, label, errors))
                        addSource(key, value, sources, label, errors);
                } else {
                    String path = participant.getName() + "." + field;
                    addSource(key, new Source(sourceField.getType().getName(), NameUtil.getNameCall(path),
                            sourceField, null, path), sources, label, errors);
                }
            }
        }
        if (unique && !mapped) errors.add(label + " has no mapped field for " + binding.path());
        else if (constant && !mapped) errors.add(label + " constant field does not map to a primary key: " + binding.path());
    }

    /** A class named by its type name, else by its participant (short) name; null when neither names exactly one. */
    private static SppCompilationUnit namedClass(SppDomain domain, String name) {
        var byType = domain.getSppClass(name);
        return byType instanceof SppClass && byType.isReal() ? byType : domain.getSppClassByShortName(name);
    }

    private static void addSource(String key, Source value, Map<String, Source> sources,
                                  String label, List<String> errors) {
        if (sources.putIfAbsent(key, value) != null) errors.add(label + " has a duplicate source for " + key);
    }

    private static boolean compatible(SppField field, Source source, String path, String label, List<String> errors) {
        String type = field.getType().getName();
        if (!type.equals(source.type()) && !acceptsNumericLiteral(type, source)) {
            errors.add(label + " has a type mismatch for " + path + ": expected " + type + ", found " + source.type());
            return false;
        }
        if (!matchingWidth(field, source)) {
            errors.add(label + " has a declared-width mismatch for " + path);
            return false;
        }
        return true;
    }

    /** Walk from the repository role back through declared take performers. */
    private static List<List<TakeStep>> takeChains(SppDomain domain, SppClass target, SppClass performer,
                                                   Set<String> visiting) {
        String targetId = ParticipantRoleBindings.identity(domain, target);
        if (!visiting.add(targetId)) return List.of();
        List<List<TakeStep>> chains = new ArrayList<>();
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppRoleMapper mapper) || mapper.getRole() == null
                    || !targetId.equals(ParticipantRoleBindings.identity(domain, mapper.getRole()))) continue;
            for (var from : mapper.getDeclaredPerformers()) {
                var step = new TakeStep(mapper, from);
                // The take source may be the performer itself or another role of the same player.
                if (ParticipantRoleBindings.identity(domain, from).equals(ParticipantRoleBindings.identity(domain, performer))
                        || SharedPlayerBinding.resolve(domain, performer, from) != null) {
                    chains.add(List.of(step));
                    continue;
                }
                for (var tail : takeChains(domain, from, performer, visiting)) {
                    List<TakeStep> chain = new ArrayList<>();
                    chain.add(step);
                    chain.addAll(tail);
                    chains.add(chain);
                }
            }
        }
        visiting.remove(targetId);
        return chains;
    }

    private static String mappedPath(SppDomain domain, List<TakeStep> chain, String path, boolean declaredOnly) {
        for (var step : chain) {
            String root = path.split("\\.", 2)[0];
            if (declaredOnly && !step.mapper().isMapSame() && !step.mapper().isTakeAll()
                    && step.mapper().getField(root) == null && !step.mapper().hasExpression(root)) return null;
            path = step.performerPath(domain, path);
            if (path == null) break;
        }
        return path;
    }

    private record TakeStep(SppRoleMapper mapper, SppClass performer) {
        String performerPath(SppDomain domain, String rolePath) {
            String[] parts = rolePath.split("\\.", 2);
            String source = parts[0];
            if (mapper.hasExpression(source)) {
                source = mapper.expressionSourcePath(source, domain);
                if (source == null) return null;
            } else if (mapper.getField(source) instanceof SppRoleField mapping) {
                if (mapping.getType() instanceof SppClass && performer.getName().equals(mapping.getEntityName())) {
                    return parts.length == 2 && scalarField(performer, parts[1]) != null ? parts[1] : null;
                }
                source = mapping.getEntityName();
            }
            if (parts.length == 2) source += "." + parts[1];
            return scalarField(performer, source) != null ? source : null;
        }
    }

    private static boolean acceptsNumericLiteral(String type, Source source) {
        if (source.field() != null || !NumericBinding.isNumeric(source.type())) return false;
        return switch (type) {
            case "short", "BigInteger" -> "int".equals(source.type()) || "long".equals(source.type());
            case "decimal", "BigDecimal" -> true;
            default -> false;
        };
    }

    private static boolean matchingWidth(SppField target, Source source) {
        if (source.field() instanceof SppField field) {
            return target.getDeclaredNumericSpecification().equals(field.getDeclaredNumericSpecification())
                    && Objects.equals(target.getDefaultStringLength(), field.getDefaultStringLength());
        }
        if (source.literal() == null) return true;
        Integer width = target.getDefaultStringLength();
        if (width != null && source.literal().startsWith("\"")) {
            String contents = source.literal().substring(1, source.literal().length() - 1);
            return UNICODE_ESCAPE.matcher(contents).replaceAll(match -> match.group(1) == null
                    ? java.util.regex.Matcher.quoteReplacement(match.group()) : "x").translateEscapes().length() <= width;
        }
        try {
            int[] dimensions = NumericBinding.dimensions(target.getDeclaredNumericSpecification());
            if (dimensions == null && !"short".equals(target.getType().getName())) return true;
            var value = numericLiteral(source.literal());
            if (dimensions == null) {
                value.shortValueExact();
                return true;
            }
            return value.setScale(dimensions[1], RoundingMode.UNNECESSARY).precision() <= dimensions[0];
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return false;
        }
    }

    static BigDecimal numericLiteral(String value) {
        String clean = value.replace("_", "");
        if (clean.matches("(?i)-?0x[0-9a-f.]+p[+-]?[0-9]+[fd]?"))
            return BigDecimal.valueOf(Double.parseDouble(clean));
        return new BigDecimal(NumericJavaRenderer.normalizeLiteral(clean));
    }

    private static Source constantSource(SppDomain domain, SppServiceCall.ReadKey key) {
        String text = key.constant();
        if ("BLANK".equals(text)) return new Source("String", text, null, null, null);
        if (key.literal()) return new Source(key.literalType(), text, null, text, null);
        var constant = domain.getConstants().get(text);
        return constant == null ? null : new Source(constant.getType().getName(), text, constant, constant.getLiteral(), null);
    }

    private static SppField scalarField(SppClass type, String path) {
        int dot = path.indexOf('.');
        var field = type.getField(dot < 0 ? path : path.substring(0, dot));
        if (field == null || field.getArrayDimension() != 0) return null;
        if (dot < 0) return field;
        return field.getType() instanceof SppClass nested ? scalarField(nested, path.substring(dot + 1)) : null;
    }

    private record Source(String type, String java, SppLocalVar field, String literal, String path) { }
}
