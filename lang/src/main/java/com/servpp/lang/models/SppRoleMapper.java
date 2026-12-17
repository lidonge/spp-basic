package com.servpp.lang.models;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.models.app.RolePlay;
import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.expr.BusinessCalculationCompiler;
import com.servpp.lang.models.app.expr.BusinessCalculationValidator;
import com.servpp.lang.models.app.expr.IExpression;
import com.servpp.lang.models.app.expr.NumericJavaRenderer;
import com.servpp.lang.models.app.expr.Reference;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

/**
 * @author lidong@date 2023-11-03@version 1.0
 */
public class SppRoleMapper extends SppService{
    private static final java.util.concurrent.atomic.AtomicLong SEQUENCE = new java.util.concurrent.atomic.AtomicLong();
    private final long sequence = SEQUENCE.getAndIncrement();
    /** Declaration order of takes; the first take of a role names its player when no APP play does. */
    public long getSequence() { return sequence; }
    SppClass role;
    List<SppClass> entities;
    private final List<SppClass> declaredPerformers = new ArrayList<>();
    List<SppClass> getDeclaredPerformers() { return declaredPerformers; }
    private final Map<String, SppParser.ExpressionContext> expressions = new LinkedHashMap<>();
    private final Map<String, IExpression> compiledExpressions = new LinkedHashMap<>();

    public void addExpression(String target, SppParser.ExpressionContext expression, SppDomain domain) {
        if (expressions.putIfAbsent(target, expression) != null)
            domain.addAppParseError("Duplicate take expression for " + role.getName() + "." + target + ".");
    }

    public boolean hasExpression(String target) { return expressions.containsKey(target); }
    SppClass valueSource() { return declaredPerformers.size() == 1 ? declaredPerformers.getFirst() : null; }

    /** A read key can use a take expression that directly references a source field. */
    String expressionSourcePath(String target, SppDomain domain) {
        var expression = expressions.get(target);
        while (expression instanceof SppParser.ParenthesesExprContext parentheses) expression = parentheses.expression();
        if (!(expression instanceof SppParser.PrimExprContext primary)
                || primary.primaryExpr().primaryExprQualified() == null || valueSource() == null) return null;
        String sourcePrefix = "$sppTakeSource.";
        var value = compileExpression(expression, domain, "$sppTakeSource");
        return value instanceof Reference reference && reference.getValue().startsWith(sourcePrefix)
                ? reference.getValue().substring(sourcePrefix.length()) : null;
    }

    public static SppRoleMapper valueMapping(SppDomain domain, SppCompilationUnit source, SppCompilationUnit target) {
        if (domain == null || source == target) return null;
        return domain.getMapsOfClass().values().stream().filter(SppRoleMapper.class::isInstance)
                .map(SppRoleMapper.class::cast).filter(mapper -> mapper.role == target && mapper.valueSource() == source
                        && mapper.getValueProjection()).findFirst().orElse(null);
    }

    /** The take that maps one source participant onto a role by value, whether or not it moves facts by name. */
    public static SppRoleMapper takeFrom(SppDomain domain, SppCompilationUnit source, SppCompilationUnit target) {
        if (domain == null || source == target) return null;
        return domain.getMapsOfClass().values().stream().filter(SppRoleMapper.class::isInstance)
                .map(SppRoleMapper.class::cast).filter(mapper -> mapper.role == target && !mapper.isAppPlay()
                        && mapper.valueSource() == source).findFirst().orElse(null);
    }

    /** Source and target facts of this mapper's resolved value projection. */
    public Map<SppField, SppField> valueFields() {
        Map<SppField, SppField> result = new LinkedHashMap<>();
        SppClass source = valueSource();
        if (source == null) return result;
        for (SppField target : role.getSppFieldList()) {
            if (target.isQuantum() || target.isSyntheticRolePerformer() || hasExpression(target.getName())) continue;
            var mapping = getField(target.getName());
            String sourceName = mapping instanceof SppRoleField renamed ? renamed.getEntityName()
                    : isMapSame() || isTakeAll() ? target.getName() : null;
            SppField origin = sourceName == null ? null : source.getField(sourceName);
            if (origin != null && target.getType().getName().equals(origin.getType().getName())
                    && target.getArrayDimension() == origin.getArrayDimension()) result.put(target, origin);
        }
        return result;
    }

    Map<String, SppParser.ExpressionContext> providerExpressions() { return java.util.Collections.unmodifiableMap(expressions); }

    IExpression compileExpression(SppParser.ExpressionContext expression, SppDomain domain, String sourceName) {
        return BusinessCalculationCompiler.pureExpression(expression, domain, reference -> {
            String root = reference.split("\\.", 2)[0];
            return valueSource().getField(root) == null ? reference : sourceName + "." + reference;
        });
    }

    public boolean getValueProjection() {
        return !isAppPlay() && valueSource() != null && valueSource() != role
                && (isMapSame() || isTakeAll() || !expressions.isEmpty())
                && (!expressions.isEmpty() || !valueFields().isEmpty());
    }
    public String getValueSourceName() { return valueSource().getName(); }
    public boolean needsValueProjector() { return !expressions.isEmpty() || !unmappedValueFields().isEmpty(); }
    public List<String> unmappedValueFields() {
        var mapped = valueFields().keySet();
        return role.getSppFieldList().stream().filter(field -> !field.isSyntheticRolePerformer() && !field.isQuantum()
                && !mapped.contains(field) && !hasExpression(field.getName())).map(SppField::getName).toList();
    }

    /**
     * Quantum facts of the target role this take would map by name (mapsame/takeall) or explicitly from a source fact.
     * A value projection never copies them: a quantum fact of a role is a position of the role player itself.
     * Returns "Source.fact -> Role.fact" descriptions, empty when nothing is lost.
     */
    public List<String> quantumTargetsNotMapped() {
        SppClass source = valueSource();
        if (source == null) return List.of();
        var lost = new ArrayList<String>();
        for (SppField target : role.getSppFieldList()) {
            if (!target.isQuantum() || target.isSyntheticRolePerformer()) continue;
            var mapping = getField(target.getName());
            String sourceName = mapping instanceof SppRoleField renamed ? renamed.getEntityName()
                    : isMapSame() || isTakeAll() ? target.getName() : null;
            SppField origin = sourceName == null ? null : source.getField(sourceName);
            if (origin != null && (mapping != null || origin.isQuantum()))
                lost.add(source.getName() + "." + origin.getName() + " onto " + role.getName() + "." + target.getName());
        }
        return lost;
    }

    List<String> validateExpressions(SppDomain domain) {
        setDeclaringDomain(domain);
        if (expressions.isEmpty()) return List.of();
        if (valueSource() == null) return List.of("Take expressions require exactly one source participant: " + getName() + ".");
        var errors = new ArrayList<String>();
        var context = expressionContext(domain);
        compiledExpressions.clear();
        expressions.forEach((name, expression) -> {
            var location = expression.getStart().getInputStream().getSourceName() + ":" + expression.getStart().getLine();
            var target = role.getField(name);
            if (target == null || target.isQuantum() || getField(name) != null) {
                errors.add(location + " Invalid take expression target " + role.getName() + "." + name + ".");
                return;
            }
            try {
                IExpression value = compileExpression(expression, domain, "$sppTakeSource");
                errors.addAll(new BusinessCalculationValidator(context).validateTakeValue(target, value).stream()
                        .map(error -> location + " " + error).toList());
                compiledExpressions.put(name, value);
            } catch (IllegalArgumentException failure) {
                errors.add(location + " " + failure.getMessage());
            }
        });
        return errors;
    }

    private SppService expressionContext(SppDomain domain) {
        var service = new SppService(getName());
        service.setFuncName(getName());
        service.setBusinessImplementation(List.of());
        service.setDeclaringDomain(domain);
        service.setBusinessConstants(domain.getConstants());
        service.addLocalVar(new SppLocalVar(valueSource(), "$sppTakeSource"));
        service.addLocalVar(new SppLocalVar(role, "$sppTakeTarget"));
        return service;
    }

    public Map<String, IExpression> valueExpressions() {
        return java.util.Collections.unmodifiableMap(compiledExpressions);
    }

    public SppService valueExpressionContext() {
        return expressionContext(getDeclaringDomain());
    }

    public String getExpressionMappings() {
        if (compiledExpressions.isEmpty()) return "";
        var renderer = new NumericJavaRenderer(expressionContext(getDeclaringDomain()));
        var result = new StringBuilder();
        compiledExpressions.forEach((name, expression) -> result.append(renderer.takeAssignment(role.getField(name), expression)).append('\n'));
        return result.toString();
    }

    public String getEntityExpressionMappings() {
        if (compiledExpressions.isEmpty()) return "";
        String source = getValueSourceName();
        return "var $sppTakeSource = (" + source + ") entities.get(\"" + source + "\");\n"
                + "var $sppTakeTarget = role;\n" + getExpressionMappings();
    }

    public String getValueProjector() {
        if (!getValueProjection()) return "";
        return """
                public %1$s project(%2$s source) {
                    return source == null ? null : projectInto(source, new %1$s());
                }
                public %1$s projectInto(%2$s $sppTakeSource, %1$s $sppTakeTarget) {
                    if ($sppTakeSource == null) return $sppTakeTarget;
                    if ($sppTakeTarget == null) $sppTakeTarget = new %1$s();
                    %3$s
                    return $sppTakeTarget;
                }
                """.formatted(role.getName(), getValueSourceName(), getValueMappings());
    }

    public String getValueMappings() {
        var result = new StringBuilder();
        valueFields().forEach((target, source) -> {
            String value = "$sppTakeSource.get" + source.getUpperName() + "()";
            if (!target.getJavaType().equals(source.getJavaType()) || !java.util.Objects.equals(target.getNumericAdapter(), source.getNumericAdapter()))
                value = NumericJavaRenderer.convertNumber(value, source, target);
            if (target.getArrayDimension() != 0 || target.getType() instanceof SppClass && target.getType().getType() != null)
                value = "com.servpp.service.runtime.ParticipantCopies.copyFacts(" + value + ")";
            result.append("$sppTakeTarget.set").append(target.getUpperName()).append('(').append(value).append(");\n");
        });
        return result.append(getExpressionMappings()).toString();
    }

    public String javaMapper() { return "new " + role.getBasePackage() + "." + role.getDomainName() + ".model." + getName() + "()"; }
    private List<List<SppClass>> alternatives = List.of();
    public List<List<SppClass>> getAlternatives() { return alternatives; }
    public void setAlternatives(List<List<SppClass>> value) { alternatives = value; }
    private boolean follower;
    /** A further take of a role whose facts are its player's: it maps its source and is not hydrated. */
    public boolean isFollower() { return follower; }
    void setFollower(boolean value) { follower = value; }
    boolean isMapSame;
    boolean isTakeAll;
    private RolePlay appPlay;

    boolean isAppPlay() { return appPlay != null; }
    void setAppPlay(RolePlay play) { appPlay = play; }

    public String getMaterializeMembers() { return com.servpp.lang.emit.native_.RoleEmit.mapperMembers(this); }
    public String getPlayCodeTables() {
        if (appPlay == null) return "";
        var declarations = new StringBuilder();
        appPlay.fields().forEach((field, source) -> {
            var target = role.getField(field);
            if (SppEnum.bindsProviderString(target, entities.get(0).getField(source))) {
                var binding = new PlayCodeBinding((SppEnum) target.getType(), appPlay.codeTables().get(field));
                declarations.append(binding.declaration("$codes_" + field));
            }
        });
        return declarations.toString();
    }

    public SppRoleMapper(String name) {
        super(name, IConstance.CompilationUnitType.rolemapper);
    }

    public SppClass getRole() {
        return role;
    }

    public void setRole(SppClass role) {
        this.role = role;
    }

    public List<SppClass> getEntities() {
        return entities;
    }

    public void setEntities(List<SppClass> value) { entities = new ArrayList<>(value); }

    public void addEntity(SppClass entity) {
        if(entities == null)
            entities = new ArrayList<>();
        entities.add(entity);
        declaredPerformers.add(entity);
    }

    public boolean isMapSame() {
        return isMapSame;
    }

    public void setMapSame(boolean mapSame) {
        isMapSame = mapSame;
    }

    public boolean isTakeAll() {
        return isTakeAll;
    }

    public void setTakeAll(boolean takeAll) {
        isTakeAll = takeAll;
    }

    /** Bind declared participant members; take never invents their structure. */
    public List<String> prepareMemberBindings() {
        List<String> errors = new ArrayList<>();
        if (role == null || entities == null) return errors;
        for (SppClass performer : entities) {
            if (performer == null) continue;
            var members = role.getSppFieldList().stream().filter(field -> field.getType().getName().equals(performer.getName())
                    && field.getArrayDimension() == 0).toList();
            var explicit = getSppFieldList().stream().filter(field -> field instanceof SppRoleField mapping
                    && mapping.getType().getName().equals(performer.getName()) && performer.getName().equals(mapping.getEntityName())).toList();
            if (members.size() > 1 && members.stream().anyMatch(member -> explicit.stream()
                    .noneMatch(mapping -> mapping.getName().equals(member.getName())))) {
                errors.add("Ambiguous performer " + performer.getName() + " in " + role.getName()
                        + "; explicitly map the declared participant members.");
                continue;
            }
            for (SppField member : members) {
                if (getField(member.getName()) != null) continue;
                addField(new SppRoleField(performer, member.getName(), performer.getName()));
            }
        }
        for (SppField mapping : getSppFieldList()) {
            SppField target = role.getField(mapping.getName());
            if (target == null) errors.add("Role mapping " + role.getName() + "." + mapping.getName()
                    + " requires a declared role member; take does not add fields.");
            else if (!target.getType().getName().equals(mapping.getType().getName()) || target.getArrayDimension() != mapping.getArrayDimension())
                errors.add("Role mapping must match the declared member type: " + role.getName() + "." + mapping.getName());
        }
        return errors;
    }

    public boolean getHasPhysicalNumericMappings() {
        return isAppPlay() || role.getSppFieldList().stream().anyMatch(SppField::isSnapshotStorageFact) || getSppFieldList().stream().anyMatch(f -> f instanceof SppRoleField m
                && entities != null && entities.stream().anyMatch(e -> e.getName().equals(m.getType().getName())
                    && e.getName().equals(m.getEntityName())))
                || entities != null && entities.stream().anyMatch(entity -> entity.getSppFieldList().stream()
                .anyMatch(field -> {
                    SppField roleField = role.getField(field.getName());
                    return roleField != null && (!roleField.getJavaType().equals(field.getJavaType())
                            || !java.util.Objects.equals(roleField.getNumericAdapter(), field.getNumericAdapter()));
                })) || getSppFieldList().stream().anyMatch(field -> {
                    if (!(field instanceof SppRoleField mapping) || entities == null) { return false; }
                    return entities.stream().anyMatch(entity -> {
                        String sourceName = entity.getName().equals(mapping.getEntityName()) ? mapping.getName() : mapping.getEntityName();
                        SppField source = entity.getField(sourceName), target = role.getField(mapping.getName());
                        return source != null && target != null && (!source.getJavaType().equals(target.getJavaType())
                                || !java.util.Objects.equals(source.getNumericAdapter(), target.getNumericAdapter()));
                    });
                });
    }

    public String getPhysicalEntityToRole() { return physicalMappings(true); }
    public String getPhysicalRoleToEntity() { return physicalMappings(false); }

    private String physicalMappings(boolean toRole) {
        StringBuilder result = new StringBuilder();
        if (entities == null) { return ""; }
        List<SppLocalVar> mappings = new ArrayList<>(getServiceBody().getSppLocalVarList());
        mappings.addAll(getSppFieldList());
        for (SppLocalVar field : mappings) {
            if (!(field instanceof SppRoleField mapping)) { continue; }
            for (SppClass entity : entities) {
                if (entity.getName().equals(mapping.getType().getName()) && entity.getName().equals(mapping.getEntityName())) {
                    if (toRole) result.append("role.set").append(mapping.getUpperName()).append("((")
                            .append(entity.getName()).append(") entities.get(\"").append(entity.getName()).append("\"));\n");
                    else result.append("if (role.get").append(mapping.getUpperName()).append("() != null) entities.put(\"")
                            .append(entity.getName()).append("\", role.get").append(mapping.getUpperName()).append("());\n");
                    break;
                }
                String sourceName = entity.getName().equals(mapping.getEntityName()) ? mapping.getName() : mapping.getEntityName();
                SppField source = entity.getField(sourceName), target = role.getField(mapping.getName());
                if (source == null || target == null) { continue; }
                if (!toRole && target.isSnapshotStorageFact()) continue;
                String object = "((" + entity.getName() + ") entities.get(\"" + entity.getName() + "\"))";
                String value = toRole ? object + ".get" + source.getUpperName() + "()" : "role.get" + target.getUpperName() + "()";
                SppField destination = toRole ? target : source;
                SppField origin = toRole ? source : target;
                if (isAppPlay() && SppEnum.bindsProviderString(target, source)) {
                    value = "$codes_" + target.getName() + (toRole ? ".decode(" : ".encode(") + value + ")";
                } else if (!source.getJavaType().equals(target.getJavaType())
                        || !java.util.Objects.equals(source.getNumericAdapter(), target.getNumericAdapter())) {
                    value = com.servpp.lang.models.app.expr.NumericJavaRenderer.convertNumber(value, origin, destination);
                }
                String receiver = toRole ? "role" : object;
                String supplier = toRole ? object : "role";
                result.append("com.servpp.service.runtime.PropertyChanges.mapped(").append(supplier)
                        .append(", \"").append(origin.getName()).append("\", ").append(receiver)
                        .append(", \"").append(destination.getName()).append("\", () -> ")
                        .append(receiver).append(".set").append(destination.getUpperName())
                        .append('(').append(value).append("));\n");
                break;
            }
        }
        return result.toString();
    }

    @Override
    public String toString() {
        return "SppRoleMapper{" +
                "role=" + role +
                ", entity=" + entities +
                ", isMapSame=" + isMapSame +
                ", isTakeAll=" + isTakeAll +
                ", serviceType=" + serviceType +
                ", funcName='" + funcName + '\'' +
                ", serviceBody=" + serviceBody +
                ", name='" + getName() + '\'' +
                ", type=" + type +
                ", sppFieldMap=" + sppFieldMap +
                '}';
    }
}
