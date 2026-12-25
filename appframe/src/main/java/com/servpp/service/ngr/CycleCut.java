package com.servpp.service.ngr;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Replies and traces cut a reference cycle where it closes: while a model is written depth
 * first, a fact whose value is an object already on the current output path (an ancestor being written) is left out,
 * and an element or map value that is such an object is left out of its collection. Everything else is written as
 * usual: an object reached twice on different paths is written in full both times. Only the classes the compiler
 * marked as able to reach a cycle ({@link SppModel.ReachesCycle}) get the check, decided once per class when the
 * mapper builds its serializer; no other class changes. Storage does not use this: a stored participant with a cycle
 * is refused ({@link ModelFacts#requireAcyclic}).
 */
public final class CycleCut extends BeanSerializerModifier {
    private static final CycleCut INSTANCE = new CycleCut();

    private CycleCut() { }

    /** Registers the cut on a mapper that writes replies or traces; returns the mapper. */
    public static ObjectMapper on(ObjectMapper mapper) {
        return mapper.registerModule(new SimpleModule("spp-reference-cycle-cut").setSerializerModifier(INSTANCE));
    }

    @Override public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription description,
                                                             List<BeanPropertyWriter> properties) {
        if (!SppModel.ReachesCycle.class.isAssignableFrom(description.getBeanClass())) return properties;
        var cut = new ArrayList<BeanPropertyWriter>(properties.size());
        // Only a plain property writer is wrapped: a virtual property (@JsonAppend), an unwrapped property or any other
        // writer has no field of its own for the copy constructor and is left as Jackson built it.
        for (var property : properties)
            cut.add(property.getClass() == BeanPropertyWriter.class ? new Cut(property) : property);
        return cut;
    }

    private static final class Cut extends BeanPropertyWriter {
        Cut(BeanPropertyWriter base) { super(base); }

        @Override public void serializeAsField(Object bean, JsonGenerator generator, SerializerProvider provider)
                throws Exception {
            Object value = get(bean);
            if (value != null) {
                if (onPath(generator, value)) return;
                Object kept = withoutAncestors(item -> onPath(generator, item), value);
                if (kept != value) {
                    generator.writeFieldName(_name);
                    provider.defaultSerializeValue(kept, generator);
                    return;
                }
            }
            super.serializeAsField(bean, generator, provider);
        }
    }

    private static boolean onPath(JsonGenerator generator, Object value) {
        for (JsonStreamContext context = generator.getOutputContext(); context != null; context = context.getParent())
            if (context.getCurrentValue() == value) return true;
        return false;
    }

    /**
     * The collection, map or array without the elements that are on the output path, at every depth (a list of lists,
     * a map whose values are lists); the value itself when nothing is left out.
     */
    private static Object withoutAncestors(Predicate<Object> onPath, Object value) {
        if (value instanceof Collection<?> items) {
            var kept = new ArrayList<Object>(items.size());
            boolean changed = false;
            for (Object item : items) {
                Object now = next(onPath, item);
                if (now != item) changed = true;
                if (now != DROPPED) kept.add(now);
            }
            return changed ? kept : value;
        }
        if (value instanceof Map<?, ?> map) {
            var kept = new LinkedHashMap<Object, Object>();
            boolean changed = false;
            for (var entry : map.entrySet()) {
                Object item = entry.getValue();
                Object now = next(onPath, item);
                if (now != item) changed = true;
                if (now != DROPPED) kept.put(entry.getKey(), now);
            }
            return changed ? kept : value;
        }
        if (value instanceof Object[] items) {
            var kept = new ArrayList<Object>(items.length);
            boolean changed = false;
            for (Object item : items) {
                Object now = next(onPath, item);
                if (now != item) changed = true;
                if (now != DROPPED) kept.add(now);
            }
            return changed ? kept.toArray(length -> java.util.Arrays.copyOf(items, length)) : value;
        }
        return value;
    }

    /** An element as it is written: {@code DROPPED} when it is on the path, else itself or its filtered copy. */
    private static Object next(Predicate<Object> onPath, Object item) {
        if (item == null) return null;
        return onPath.test(item) ? DROPPED : withoutAncestors(onPath, item);
    }

    /**
     * A fact written below the given objects (a participant and the objects down to the fact's owner), as a reply
     * writes it: null when the fact is one of those objects (it is left out), else the fact without the elements that
     * are one of them, at every depth.
     */
    public static Object belowAncestors(Object fact, Object[] ancestors) {
        Predicate<Object> on = item -> {
            for (Object ancestor : ancestors) if (ancestor == item) return true;
            return false;
        };
        return on.test(fact) ? null : withoutAncestors(on, fact);
    }

    private static final Object DROPPED = new Object();
}
