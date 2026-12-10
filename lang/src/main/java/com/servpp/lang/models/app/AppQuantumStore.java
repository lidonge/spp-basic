package com.servpp.lang.models.app;

import java.util.ArrayList;
import java.util.List;

import com.servpp.lang.models.Annotation;

public class AppQuantumStore extends Annotation {
    private String name;
    private final List<String> attributeIds = new ArrayList<>();
    /** attributeId -> declared business account field path ({@code Owner.field}), from {@code attribute X.q account X.f;}. */
    private final java.util.Map<String, String> accountKeys = new java.util.LinkedHashMap<>();

    public java.util.Map<String, String> getAccountKeys() {
        return accountKeys;
    }

    public AppQuantumStore(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<String> getAttributeIds() {
        return attributeIds;
    }

    public void addAttributeId(String attributeId) {
        attributeIds.add(attributeId);
    }
}
