package com.servpp.service.ngr;

import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Test-only base for hand-written beans: implements {@link SppModel} over the bean properties. Generated models carry
 * the generated equivalent; this exists so unit tests can use small beans. Reflection is allowed here (test code).
 */
public abstract class TestModel implements SppModel {
    private List<java.lang.reflect.Field> fields() {
        var result = new ArrayList<java.lang.reflect.Field>();
        for (var field : getClass().getFields())
            if (!java.lang.reflect.Modifier.isStatic(field.getModifiers()) && !java.lang.reflect.Modifier.isFinal(field.getModifiers())) result.add(field);
        return result;
    }
    private static java.lang.reflect.Method open(java.lang.reflect.Method method) { method.setAccessible(true); return method; }
    private static java.lang.reflect.Field accessible(java.lang.reflect.Field field) { field.setAccessible(true); return field; }
    @Override public boolean equals(Object other) {
        if (other == this) return true;
        if (other == null || other.getClass() != getClass()) return false;
        for (String name : sppProperties()) if (!java.util.Objects.deepEquals(sppGet(name), ((SppModel) other).sppGet(name))) return false;
        return true;
    }
    @Override public int hashCode() {
        int h = getClass().hashCode();
        for (String name : sppProperties()) h = 31 * h + java.util.Objects.hashCode(sppGet(name));
        return h;
    }
    private java.lang.reflect.Field field(String name) {
        for (var field : fields()) if (field.getName().equals(name)) return field;
        return null;
    }
    private List<PropertyDescriptor> properties() {
        try {
            var result = new ArrayList<PropertyDescriptor>();
            for (var property : Introspector.getBeanInfo(getClass(), Object.class).getPropertyDescriptors())
                if (property.getReadMethod() != null) result.add(property);
            return result;
        } catch (java.beans.IntrospectionException failure) { throw new IllegalStateException(failure); }
    }
    private PropertyDescriptor property(String name) {
        for (var property : properties()) if (property.getName().equals(name)) return property;
        if (field(name) != null) return null;
        throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: " + getClass().getName() + "." + name);
    }
    @Override public String[] sppProperties() {
        var names = new ArrayList<String>();
        for (var property : properties()) names.add(property.getName());
        for (var field : fields()) if (!names.contains(field.getName())) names.add(field.getName());
        return names.toArray(String[]::new);
    }
    @Override public void sppEach(BiConsumer<String, Object> visitor) { for (String name : sppProperties()) visitor.accept(name, sppGet(name)); }
    @Override public Object sppGet(String name) {
        try { var p = property(name); return p == null ? accessible(field(name)).get(this) : open(p.getReadMethod()).invoke(this); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    @Override public void sppSet(String name, Object value) {
        try { var p = property(name); if (p == null) accessible(field(name)).set(this, value); else if (p.getWriteMethod() != null) open(p.getWriteMethod()).invoke(this, value); else if (field(name) != null) accessible(field(name)).set(this, value); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    @Override public void sppSetNumber(String name, java.math.BigDecimal value) {
        sppSet(name, ModelFacts.numberAs(value, sppType(name)));
    }
    @Override public Class<?> sppType(String name) { var p = property(name); return p == null ? field(name).getType() : p.getPropertyType(); }
    @Override public Object sppNewFact(String name) {
        try { return sppType(name).getConstructor().newInstance(); } catch (ReflectiveOperationException e) { return null; }
    }
    @Override public Object sppConvert(String name, Object value, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        return mapper.convertValue(value, mapper.constructType(property(name) == null ? field(name).getGenericType() : property(name).getWriteMethod().getGenericParameterTypes()[0]));
    }
    @Override public SppModel sppNew() {
        try { return getClass().getConstructor().newInstance(); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    @Override public void sppAssign(SppModel target) { for (String name : sppProperties()) target.sppSet(name, sppGet(name)); }
    @Override public SppModel sppCopy() {
        SppModel copy = sppNew();
        for (String name : sppProperties()) copy.sppSet(name, ModelFacts.copy(sppGet(name)));
        return copy;
    }
}
