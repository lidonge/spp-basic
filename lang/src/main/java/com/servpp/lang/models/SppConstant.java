package com.servpp.lang.models;

/** A named, immutable business fact; String translations are APP/PHY choices. */
public final class SppConstant extends SppLocalVar {
    private final String domain;
    private final String literal;
    private final SppDomain owner;
    public SppConstant(SppCompilationUnit type, String name, String domain, String literal) { this(type, name, null, domain, literal); }
    public SppConstant(SppCompilationUnit type, String name, SppDomain owner, String literal) {
        this(type, name, owner, owner.getName(), literal);
    }
    private SppConstant(SppCompilationUnit type, String name, SppDomain owner, String domain, String literal) {
        super(type, name);
        this.owner = owner;
        this.domain = domain;
        this.literal = literal;
    }
    public String getLiteral() { return literal; }
    public String getQualifiedName() { return domain + "." + getName(); }
    public String getJavaValue() {
        String value = literal;
        if ("DateTime".equals(getType().getName()) && literal.startsWith("\""))
            return "java.time.Instant.ofEpochMilli(" + com.servpp.lang.general.expr.InstantText.epochMillis(literal.substring(1, literal.length() - 1)) + "L)";
        if ("Date".equals(getType().getName()) && literal.startsWith("\"")) {
            var day = java.time.LocalDate.parse(literal.substring(1, literal.length() - 1));
            return "java.time.LocalDate.of(" + day.getYear() + ", " + day.getMonthValue() + ", " + day.getDayOfMonth() + ")";
        }
        if ("java.math.BigDecimal".equals(getJavaType())) value = "new java.math.BigDecimal(\"" + literal + "\")";
        if ("java.math.BigInteger".equals(getJavaType())) value = "new java.math.BigInteger(\"" + literal + "\")";
        if (needsLongSuffix()) value = literal.startsWith("-") ? "(" + literal + "L)" : literal + "L";
        if ("String".equals(getType().getName()))
            return localized(value);
        else if (value.startsWith("-")) value = "(" + value + ")";
        return value;
    }
    /**
     * The String value as emitted code: the S++ literal itself, or, when APP translates this constant, a switch over the
     * request locale with one case per translated supported locale (decided here, at generation time).
     */
    private String localized(String value) {
        if (owner == null) return value;
        var rules = owner.getRuleBlock();
        var cases = new StringBuilder();
        for (var translation : rules.getConstantTranslations().entrySet()) {
            String locale = translation.getKey();
            if (locale.equals(rules.getDefaultLocale()) || !rules.getSupportedLocales().contains(locale)) continue;
            String text = translation.getValue().get(getName());
            if (text == null) continue;
            cases.append("case \"").append(locale).append("\" -> \"")
                    .append(javaEscape(com.servpp.lang.models.app.ReplyFormats.text(text))).append("\"; ");
        }
        if (cases.length() == 0) return value;
        return "(switch (com.servpp.service.runtime.InternationalizedConstants.locale()) { " + cases + "default -> " + value + "; })";
    }
    public static String javaEscape(String text) {
        var out = new StringBuilder();
        for (char c : text.toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if (c < 0x20) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
            }
        }
        return out.toString();
    }
    /** An integer literal outside the int range is not a valid Java int literal; it must carry L. */
    private boolean needsLongSuffix() {
        if (!"long".equals(getJavaType()) && !"Long".equals(getJavaType()) && !"java.lang.Long".equals(getJavaType())) return false;
        if (!literal.matches("[+-]?[0-9]+")) return false;
        var number = new java.math.BigInteger(literal.startsWith("+") ? literal.substring(1) : literal);
        return number.bitLength() > 31;
    }
}
