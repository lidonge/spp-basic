package com.servpp.lang.models;

/** A named, immutable business fact; String translations are APP/PHY choices. */
public final class SppConstant extends SppLocalVar {
    private final String domain;
    private final String literal;
    public SppConstant(SppCompilationUnit type, String name, String domain, String literal) {
        super(type, name);
        this.domain = domain;
        this.literal = literal;
    }
    public String getLiteral() { return literal; }
    public String getQualifiedName() { return domain + "." + getName(); }
    public String getJavaValue() {
        String value = literal;
        if ("Date".equals(getType().getName()) && literal.startsWith("\"")) {
            var day = java.time.LocalDate.parse(literal.substring(1, literal.length() - 1));
            return "java.time.LocalDate.of(" + day.getYear() + ", " + day.getMonthValue() + ", " + day.getDayOfMonth() + ")";
        }
        if ("java.math.BigDecimal".equals(getJavaType())) value = "new java.math.BigDecimal(\"" + literal + "\")";
        if ("java.math.BigInteger".equals(getJavaType())) value = "new java.math.BigInteger(\"" + literal + "\")";
        if (needsLongSuffix()) value = literal.startsWith("-") ? "(" + literal + "L)" : literal + "L";
        if ("String".equals(getType().getName()))
            return "com.servpp.service.runtime.InternationalizedConstants.stringValue(\"" + getQualifiedName() + "\", " + value + ")";
        else if (value.startsWith("-")) value = "(" + value + ")";
        return value;
    }
    /** An integer literal outside the int range is not a valid Java int literal; it must carry L. */
    private boolean needsLongSuffix() {
        if (!"long".equals(getJavaType()) && !"Long".equals(getJavaType()) && !"java.lang.Long".equals(getJavaType())) return false;
        if (!literal.matches("[+-]?[0-9]+")) return false;
        var number = new java.math.BigInteger(literal.startsWith("+") ? literal.substring(1) : literal);
        return number.bitLength() > 31;
    }
}
