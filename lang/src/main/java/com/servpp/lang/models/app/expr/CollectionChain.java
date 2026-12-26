package com.servpp.lang.models.app.expr;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppField;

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
    /** The position of a[i] / a[i].field (terminal {@code at}), else null. */
    public final IExpression index;

    private CollectionChain(IExpression base, String basePath, boolean baseLocal, ArrayExpression filter, String projection, String terminal) {
        this(base, basePath, baseLocal, filter, projection, terminal, null);
    }

    private CollectionChain(IExpression base, String basePath, boolean baseLocal, ArrayExpression filter, String projection, String terminal,
                            IExpression index) {
        this.base = base; this.basePath = basePath; this.baseLocal = baseLocal;
        this.filter = filter; this.projection = projection; this.terminal = terminal; this.index = index;
    }

    /** The expression an emitter renders next to the base: the position for a[i], the predicate for a filter, else null. */
    public IExpression uniqueLookup() {
        if (!"first".equals(terminal) || projection != null || filter == null
                || !(base instanceof CalculationReference source) || !(source.field instanceof com.servpp.lang.models.SppField field)
                || !field.isArrayUnique() || field.getArrayOrderKey() == null
                || !(filter.condition instanceof IOperationExpression comparison) || !"==".equals(comparison.getOperation().getOperator())
                || !(comparison.getLeft() instanceof CalculationReference left) || !field.getArrayOrderKey().equals(left.getValue())
                || field.memberStorage() != null && !field.getArrayOrderKey().equals(field.memberStorage().key())) return null;
        var right = comparison.getRight();
        return right instanceof Literal || right instanceof CalculationReference ref && ref.filterReceiver == null ? right : null;
    }

    public IExpression selector() { return index != null ? index : filter == null ? null : filter.condition; }

    /** The chain an array-selection expression denotes, or null when it is a String or Date property. */
    public static CollectionChain of(ArrayExpression array) {
        String terminal = null, projection = null;
        ArrayExpression node = array;
        if (node.textMember != null || node.dateMember != null) return null;
        if (node.index) return new CollectionChain(node.source, null, false, null, null, "at", node.condition);
        if (node.indexedField && node.source instanceof ArrayExpression selection && !selection.index) {
            var inner = of(selection);
            return new CollectionChain(inner.base, inner.basePath, inner.baseLocal, inner.filter, node.member, inner.terminal);
        }
        if (node.indexedField && node.source instanceof ArrayExpression indexed)
            return new CollectionChain(indexed.source, null, false, null, node.member, "at", indexed.condition);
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

    /** Optional scalar projected by a selector or an extremum. Sum always has a value, even on an empty input. */
    public static SppField nullableNumericRead(IExpression expression) {
        if (expression instanceof ArrayExpression array) {
            var chain = of(array);
            if (chain == null || chain.projection == null || chain.base == null
                    || !("at".equals(chain.terminal) || "first".equals(chain.terminal) || "last".equals(chain.terminal)
                    || "min".equals(chain.terminal) || "max".equals(chain.terminal))) return null;
            return chain.base.getReturnType() instanceof SppClass element ? optionalField(element, chain.projection) : null;
        }
        // An unfiltered projection such as shelf.blocks.bonus.min is a single reference.
        if (expression instanceof CalculationReference ref && ref.projectionField != null && ref.root != null
                && ref.collectionMember != null && java.util.Set.of("min", "max", "first", "last").contains(ref.collectionMember)) {
            String path = of(ref).basePath;
            int dot = path.indexOf('.');
            var type = ref.root.getType();
            if (dot >= 0 && type instanceof SppClass owner) {
                var fields = owner.fieldChain(path.substring(dot + 1));
                if (fields == null) return null;
                type = fields.getLast().getType();
            }
            if (type instanceof SppClass element) return optionalField(element, ref.projectionField);
        }
        return null;
    }

    private static SppField optionalField(SppClass element, String name) {
        var field = element.getField(name);
        return field != null && field.isNullableNumeric() && field.getArrayDimension() == 0 ? field : null;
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
    public String java(String source, String predicate) { return java(RUNTIME, source, predicate); }

    /** As {@link #java(String, String)}, calling the collection helpers of the given runtime class. */
    public String java(String runtime, String source, String predicate) {
        String element = filter != null ? filter.elementName : "$sppE";
        String field = projection == null ? null : element + " -> " + NameUtil.getNameCall(element + "." + projection);
        // a[i]: the predicate slot carries the rendered position
        if (index != null) return projection == null ? runtime + ".at(" + source + ", " + predicate + ")"
                : runtime + ".atOf(" + source + ", " + predicate + ", " + field + ")";
        String pred = predicate == null ? "null" : element + " -> " + predicate;
        String identity = element + " -> " + element;
        if (terminal == null) return projection == null ? runtime + ".filter(" + source + ", " + pred + ")"
                : runtime + ".project(" + source + ", " + pred + ", " + field + ")";
        if (predicate == null && projection == null && java.util.Set.of("length", "first", "last").contains(terminal))
            return runtime + "." + terminal + "(" + source + ")";
        return switch (terminal) {
            case "length" -> runtime + ".count(" + source + ", " + pred + ")";
            case "exists" -> runtime + ".exists(" + source + ", " + pred + ")";
            case "empty" -> "!" + runtime + ".exists(" + source + ", " + pred + ")";
            case "first", "last" -> projection == null ? runtime + "." + terminal + "(" + source + ", " + pred + ")"
                    : runtime + "." + terminal + "Of(" + source + ", " + pred + ", " + field + ")";
            case "sum", "min", "max" -> runtime + "." + terminal + "(" + source + ", " + pred + ", " + (field == null ? identity : field) + ")";
            default -> throw new IllegalArgumentException("Unknown array member " + terminal);
        };
    }

    /** The runtime let/letList overloads take up to this many locals. */
    public static final int MAX_CAPTURE = 8;

    /**
     * A predicate lambda may only capture effectively final locals. Locals the predicate reads are therefore passed in by value:
     * runtime.let(a, b, ($cap_a, $cap_b) -> chain), so a local that is reassigned later still works.
     */
    public static String captureLocals(String runtime, String localPrefix, String rendered, boolean array) {
        var matcher = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(localPrefix) + "[A-Za-z0-9_]+").matcher(rendered);
        var names = new java.util.LinkedHashSet<String>();
        while (matcher.find()) names.add(matcher.group());
        String result = rendered;
        // An inner chain that captures the same local was already wrapped by its own let: the outer capture gets a fresh lambda
        // parameter name, so the nested lambdas never declare one parameter twice.
        var captures = new java.util.LinkedHashMap<String, String>();
        for (String name : names) {
            String capture = "$cap" + name.replace("$", "_");
            while (rendered.contains(capture)) capture += "_";
            captures.put(name, capture);
            result = result.replaceAll(java.util.regex.Pattern.quote(name) + "(?![A-Za-z0-9_])", java.util.regex.Matcher.quoteReplacement(capture));
        }
        // All locals go in one call: nested let(a, $a -> let(b, ...)) would read b inside the outer lambda and capture it.
        var ordered = new java.util.ArrayList<>(names);
        if (ordered.size() > MAX_CAPTURE) throw new IllegalArgumentException(
                "A filter reads more than " + MAX_CAPTURE + " local variables; copy some of them into one record first");
        if (!ordered.isEmpty()) {
            String args = String.join(", ", ordered);
            String params = ordered.stream().map(captures::get).collect(java.util.stream.Collectors.joining(", "));
            result = runtime + (array ? ".letList(" : ".let(") + args + ", " + (ordered.size() == 1 ? params : "(" + params + ")") + " -> " + result + ")";
        }
        return result;
    }
}
