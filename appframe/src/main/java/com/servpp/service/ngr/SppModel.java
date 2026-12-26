package com.servpp.service.ngr;

/**
 * Typed access to a generated model class (NGR S4). Every model emitted from S++ implements it with code the generator
 * writes from the model's schema: property names, typed reads and writes, conversion to the declared property type,
 * shallow assignment and deep copy of facts. The runtime reads and writes facts only through this interface, never
 * through reflection. Property names are the declared S++ field names.
 */
public interface SppModel {
    /** The declared property names, own and inherited, in declaration order. The array is shared; do not modify it. */
    String[] sppProperties();

    /** A numeric field declared with ? retains a missing value on input. */
    default boolean sppNullableNumeric(String property) { return false; }

    /** Calls the visitor with every property name and its current value, in declaration order. */
    void sppEach(java.util.function.BiConsumer<String, Object> visitor);

    Object sppGet(String property);

    /** Writes a value of the declared property type (an unchecked cast the generated code performs). */
    void sppSet(String property, Object value);

    /** Writes an exact number to a numeric property, narrowed to the declared type (BigDecimal, Long, Integer, Double...). */
    void sppSetNumber(String property, java.math.BigDecimal value);

    /** The declared Java class of a property (List or Map for containers). */
    Class<?> sppType(String property);

    /** A new empty instance of the nested model a property holds, or null when the property is not a nested model. */
    Object sppNewFact(String property);

    /** Converts a value (a bean of another class, a map, a list) to the declared type of the property. */
    Object sppConvert(String property, Object value, com.fasterxml.jackson.databind.ObjectMapper mapper);

    /** A new empty instance of the same class. */
    SppModel sppNew();

    /** Writes every property of this instance to the target (same class), shallow. */
    void sppAssign(SppModel target);

    /** A deep copy of the facts (nested models, lists, maps, arrays); storage identity and confirmation travel out of band. */
    SppModel sppCopy();

    /**
     * Marks a model from which a reference cycle of declared participant facts can be reached; the compiler decides
     * from the type graph and adds it only then. A reply or trace writer cuts such a model's cycles where they close
     * ({@link CycleCut}); storage refuses them ({@link ModelFacts#requireAcyclic}). Other models are never walked.
     */
    interface ReachesCycle { }
}
