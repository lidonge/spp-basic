package com.servpp.lang.emit.native_;

/**
 * NGR seam (docs/ngr/extension-points.md). S4: role binding, accessors, local delegates, calculation metadata, array retirement.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 *
 * <p>Typed model access: every generated model class implements {@code com.servpp.service.ngr.SppModel} with accessors
 * emitted from its schema (property names, typed get/set/convert, shallow assign, deep copy, fresh instance), so the
 * runtime never reads or writes a model through reflection.
 */
public final class RoleEmit {
    private RoleEmit() { }

    private static final String IMPLEMENTS_OLD =
            "{{#vendorExtensions.x-implements}}{{#-first}} implements {{{.}}}{{/-first}}{{^-first}}, {{{.}}}{{/-first}}{{/vendorExtensions.x-implements}} {";
    private static final String IMPLEMENTS_NEW =
            " implements com.servpp.service.ngr.SppModel{{#vendorExtensions.x-implements}}, {{{.}}}{{/vendorExtensions.x-implements}} {";

    private static final String NULLABLE =
            "{{#openApiNullable}}{{#isNullable}}JsonNullable<{{{datatypeWithEnum}}}>{{/isNullable}}{{^isNullable}}{{{datatypeWithEnum}}}{{/isNullable}}{{/openApiNullable}}{{^openApiNullable}}{{{datatypeWithEnum}}}{{/openApiNullable}}";

    private static final String GETTER = "get{{#lambda.titlecase}}{{baseName}}{{/lambda.titlecase}}";
    private static final String SETTER = "set{{#lambda.titlecase}}{{baseName}}{{/lambda.titlecase}}";

    /** The pojo template of the native target with the typed model access block (see class comment). */
    public static String modelAccessTemplate(String pojo) {
        if (!pojo.contains(IMPLEMENTS_OLD)) throw new IllegalStateException("MODEL_TEMPLATE_UNEXPECTED: class declaration");
        pojo = pojo.replace(IMPLEMENTS_OLD, IMPLEMENTS_NEW);
        int end = pojo.lastIndexOf('}');
        if (end < 0) throw new IllegalStateException("MODEL_TEMPLATE_UNEXPECTED: no class end");
        String block = """

  // ---- generated typed model access (com.servpp.service.ngr.SppModel) ----
  private static final String[] $SPP_PROPERTIES = { {{#allVars}}"{{baseName}}"{{^-last}}, {{/-last}}{{/allVars}} };

  @Override
  public String[] sppProperties() { return $SPP_PROPERTIES; }

  @Override
  public Object sppGet(String property) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": return @GETTER@();
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public void sppEach(java.util.function.BiConsumer<String, Object> visitor) {
    {{#allVars}}
    visitor.accept("{{baseName}}", @GETTER@());
    {{/allVars}}
  }

  @Override
  @SuppressWarnings("unchecked")
  public void sppSet(String property, Object value) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": @SETTER@((@NULLABLE@) value); return;
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public void sppSetNumber(String property, java.math.BigDecimal value) {
    switch (property) {
    {{#allVars}}
    {{#isNumeric}}
      case "{{baseName}}": @SETTER@(com.servpp.service.ngr.ModelFacts.numberAs(value, {{{datatypeWithEnum}}}.class)); return;
    {{/isNumeric}}
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_NOT_NUMERIC: {{classname}}." + property);
    }
  }

  @Override
  public Class<?> sppType(String property) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": return {{#isArray}}java.util.List.class{{/isArray}}{{#isMap}}java.util.Map.class{{/isMap}}{{^isContainer}}{{{datatypeWithEnum}}}.class{{/isContainer}};
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public Object sppNewFact(String property) {
    switch (property) {
    {{#allVars}}
    {{#isModel}}
      case "{{baseName}}": return new {{{datatypeWithEnum}}}();
    {{/isModel}}
    {{/allVars}}
      default: return null;
    }
  }

  @Override
  public Object sppConvert(String property, Object value, com.fasterxml.jackson.databind.ObjectMapper mapper) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": return mapper.convertValue(value, new com.fasterxml.jackson.core.type.TypeReference<@NULLABLE@>() { });
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public {{classname}} sppNew() { return new {{classname}}(); }

  @Override
  public void sppAssign(com.servpp.service.ngr.SppModel target) {
    {{classname}} to = ({{classname}}) target;
    {{#allVars}}
    to.@SETTER@(@GETTER@());
    {{/allVars}}
  }

  @Override
  public {{classname}} sppCopy() {
    {{classname}} copy = new {{classname}}();
    {{#allVars}}
    copy.@SETTER@(com.servpp.service.ngr.ModelFacts.copy(@GETTER@()));
    {{/allVars}}
    return copy;
  }
""".replace("@GETTER@", GETTER).replace("@SETTER@", SETTER).replace("@NULLABLE@", NULLABLE);
        return pojo.substring(0, end) + block + pojo.substring(end);
    }

    /**
     * The role-binding plans of the service's domain as a constant of the generated class: one plan per take mapping
     * of a role that has several takes (a single-take role keeps its facts independent of the performer).
     * Emitted from the domain's mappings at generation time; the runtime reads no catalog.
     */
    public static String roleBindingPlansField(com.servpp.lang.models.SppService service) {
        var domain = service.getDeclaringDomain();
        var plans = new java.util.ArrayList<com.servpp.lang.models.SppRoleMapper>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof com.servpp.lang.models.SppRoleMapper mapper && mapper.getRole() != null
                    && mapper.getEntities() != null && !mapper.getEntities().isEmpty()) plans.add(mapper);
        var perRole = new java.util.LinkedHashMap<String, Integer>();
        for (var mapper : plans) perRole.merge(mapper.getRole().getName(), 1, Integer::sum);
        var items = new java.util.ArrayList<String>();
        for (var mapper : plans) {
            if (perRole.get(mapper.getRole().getName()) < 2) continue;
            var performers = new java.util.ArrayList<String>();
            for (var entity : mapper.getEntities()) if (entity != null && entity.getName() != null) performers.add("\"" + entity.getName() + "\"");
            if (performers.isEmpty()) continue;
            items.add("new com.servpp.service.runtime.GeneratedRoleIdentityContextBinder.RoleBindingPlan(\""
                    + mapper.getRole().getName() + "\", java.util.List.of(" + String.join(", ", performers) + "))");
        }
        return "    private static final java.util.List<com.servpp.service.runtime.GeneratedRoleIdentityContextBinder.RoleBindingPlan> $SPP_ROLE_PLANS = java.util.List.of("
                + String.join(", ", items) + ");";
    }
}
