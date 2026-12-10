package com.servpp.lang.models.app.expr;

import com.servpp.lang.general.NameUtil;

/**
 * An array chain a[cond].field.terminal viewed as one loop: a base collection, an optional element predicate, an optional
 * projected field and an optional terminal (first, last, length, exists, empty, sum, min, max). Every emit target renders the
 * whole chain as a single loop with no intermediate array.
 */
public final class CollectionChain {
    /** The array-valued base, or null when the base is the reference path {@link #basePath}. */
    public final IExpression base;
    public final String basePath;
    public final boolean baseLocal;
    public final ArrayExpression filter;
    public final String projection;
    public final String terminal;

    private CollectionChain(IExpression base, String basePath, boolean baseLocal, ArrayExpression filter, String projection, String terminal) {
        this.base = base; this.basePath = basePath; this.baseLocal = baseLocal;
        this.filter = filter; this.projection = projection; this.terminal = terminal;
    }

    /** The chain an array-selection expression denotes, or null when it is a String or Date property. */
    public static CollectionChain of(ArrayExpression array) {
        String terminal = null, projection = null;
        ArrayExpression node = array;
        if (node.textMember != null || node.dateMember != null) return null;
        if (node.member != null && BusinessCalculationValidator.COLLECTION_MEMBERS.contains(node.member)) {
            terminal = node.member;
            if (!(node.source instanceof ArrayExpression inner)) return new CollectionChain(node.source, null, false, null, null, terminal);
            node = inner;
        }
        if (node.projection) { projection = node.member; if (!(node.source instanceof ArrayExpression inner)) return new CollectionChain(node.source, null, false, null, projection, terminal); node = (ArrayExpression) node.source; }
        ArrayExpression filter = null;
        IExpression source = node;
        if (node.member == null) { filter = node; source = node.source; }
        return new CollectionChain(source, null, false, filter, projection, terminal);
    }

    /** The chain a reference like lines.amount.sum or lines.exists denotes, or null for an ordinary reference. */
    public static CollectionChain of(CalculationReference reference) {
        if (reference.collectionMember == null && reference.projectionField == null) return null;
        String path = reference.getValue();
        if (reference.collectionMember != null) path = path.substring(0, path.length() - reference.collectionMember.length() - 1);
        if (reference.projectionField != null) path = path.substring(0, path.length() - reference.projectionField.length() - 1);
        return new CollectionChain(null, path, reference.local, null, reference.projectionField, reference.collectionMember);
    }

    public static final String RUNTIME = "com.servpp.service.runtime.ParticipantCollections";

    /** Java for the chain, given the rendered base and predicate. */
    public String java(String source, String predicate) {
        String element = filter != null ? filter.elementName : "$sppE";
        String pred = predicate == null ? "null" : element + " -> " + predicate;
        String field = projection == null ? null : element + " -> " + NameUtil.getNameCall(element + "." + projection);
        String identity = element + " -> " + element;
        if (terminal == null) return projection == null ? RUNTIME + ".filter(" + source + ", " + pred + ")"
                : RUNTIME + ".project(" + source + ", " + pred + ", " + field + ")";
        if (predicate == null && projection == null && java.util.Set.of("length", "first", "last").contains(terminal))
            return RUNTIME + "." + terminal + "(" + source + ")";
        return switch (terminal) {
            case "length" -> RUNTIME + ".count(" + source + ", " + pred + ")";
            case "exists" -> RUNTIME + ".exists(" + source + ", " + pred + ")";
            case "empty" -> "!" + RUNTIME + ".exists(" + source + ", " + pred + ")";
            case "first", "last" -> projection == null ? RUNTIME + "." + terminal + "(" + source + ", " + pred + ")"
                    : RUNTIME + "." + terminal + "Of(" + source + ", " + pred + ", " + field + ")";
            case "sum", "min", "max" -> RUNTIME + "." + terminal + "(" + source + ", " + pred + ", " + (field == null ? identity : field) + ")";
            default -> throw new IllegalArgumentException("Unknown array member " + terminal);
        };
    }
}
