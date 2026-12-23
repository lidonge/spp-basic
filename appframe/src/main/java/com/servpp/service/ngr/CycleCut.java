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
        for (var property : properties) cut.add(property instanceof Cut ? property : new Cut(property));
        return cut;
    }

    private static final class Cut extends BeanPropertyWriter {
        Cut(BeanPropertyWriter base) { super(base); }

        @Override public void serializeAsField(Object bean, JsonGenerator generator, SerializerProvider provider)
                throws Exception {
            Object value = get(bean);
            if (value != null) {
                if (onPath(generator, value)) return;
                Object kept = withoutAncestors(generator, value);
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

    /** The collection, map or array without the elements that are on the output path; the value itself when none is. */
    private static Object withoutAncestors(JsonGenerator generator, Object value) {
        if (value instanceof Collection<?> items) {
            boolean any = false;
            for (Object item : items) if (item != null && onPath(generator, item)) { any = true; break; }
            if (!any) return value;
            var kept = new ArrayList<Object>(items.size());
            for (Object item : items) if (item == null || !onPath(generator, item)) kept.add(item);
            return kept;
        }
        if (value instanceof Map<?, ?> map) {
            boolean any = false;
            for (Object item : map.values()) if (item != null && onPath(generator, item)) { any = true; break; }
            if (!any) return value;
            var kept = new LinkedHashMap<Object, Object>();
            map.forEach((key, item) -> { if (item == null || !onPath(generator, item)) kept.put(key, item); });
            return kept;
        }
        if (value instanceof Object[] items) {
            int count = 0;
            for (Object item : items) if (item == null || !onPath(generator, item)) count++;
            if (count == items.length) return value;
            Object[] kept = java.util.Arrays.copyOf(items, count);
            int index = 0;
            for (Object item : items) if (item == null || !onPath(generator, item)) kept[index++] = item;
            return kept;
        }
        return value;
    }
}
