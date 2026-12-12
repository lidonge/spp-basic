package com.servpp.lang.models;

import com.servpp.lang.general.IConstance;

import java.util.ArrayList;
import java.util.List;

/**
 * @author lidong@date 2023-11-28@version 1.0
 */
public class SppEnum extends SppCompilationUnit{
    List<SppEnumItem> items = new ArrayList<>();

    /** A value every member carries: {@code Enum Period(int months) { MONTHLY(1) }} declares months. */
    public record ValueField(String type, String name) { }

    private final List<ValueField> valueFields = new ArrayList<>();

    public List<ValueField> getValueFields() { return valueFields; }

    public ValueField valueField(String name) {
        return valueFields.stream().filter(field -> field.name().equals(name)).findFirst().orElse(null);
    }

    /** The literal text of a member's value for the named field, or null. */
    public String valueOf(SppEnumItem item, String name) {
        for (int i = 0; i < valueFields.size(); i++)
            if (valueFields.get(i).name().equals(name) && i < item.getValues().size()) return item.getValues().get(i);
        return null;
    }

    public SppEnum(String name) {
        super(name);
        setType(IConstance.CompilationUnitType.Enum);
    }

    public List<SppEnumItem> getItems() {
        return items;
    }

    public SppEnumItem getWireItem(String value) {
        return items.stream().filter(item -> item.acceptsWireValue(value)).findFirst().orElse(null);
    }

    static boolean bindsProviderString(SppField consumer, SppField provider) {
        return consumer.getArrayDimension() == 0 && provider.getArrayDimension() == 0
                && consumer.getType() instanceof SppEnum
                && "String".equals(provider.getType().getName());
    }

    boolean needsPlayCodeTable() {
        return items.stream().noneMatch(item -> !item.getAliases().isEmpty())
                || items.stream().anyMatch(item -> item.getFallback() == null && item.getAliases().isEmpty());
    }

    public String codeFactory() {
        return preservesUnknownWireValues() ? "fromValue" : "fromCode";
    }

    public boolean preservesUnknownWireValues() {
        return getFallbackItem(SppEnumItem.Fallback.OTHER) != null;
    }

    public SppEnumItem getOtherItem() {
        SppEnumItem explicit = getFallbackItem(SppEnumItem.Fallback.OTHER);
        return explicit != null ? explicit : items.stream()
                .filter(item -> item.getFallback() == null && "OTHER".equals(item.getName()))
                .findFirst().orElse(null);
    }

    public SppEnumItem getFallbackItem(SppEnumItem.Fallback fallback) {
        return items.stream().filter(item -> item.getFallback() == fallback).findFirst().orElse(null);
    }

    public SppEnumItem getMissingItem() {
        SppEnumItem explicit = getFallbackItem(SppEnumItem.Fallback.NULL);
        return explicit != null ? explicit : getOtherItem();
    }

}
