package com.servpp.lang.models.app;

import java.util.ArrayList;
import java.util.List;

public class AppIndex {
    private String name;
    private boolean unique;
    public boolean isUnique() { return unique; }
    public void setUnique(boolean value) { unique = value; }
    private List<String> paths = new ArrayList<>();

    public AppIndex(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    /**
     * The DDL name of a declared index: its own name, or for an anonymous {@code index(a, b)} a name derived from its
     * paths ({@code idx_a_b}), so the declaration still produces exactly one (composite) index.
     */
    public String declaredName(AppTable table) {
        if (getName() != null) return getName();
        String prefix = table.getEntity() == null ? "" : table.getEntity().getName() + ".";
        var parts = new ArrayList<String>();
        for (String path : getPaths()) parts.add((path.startsWith(prefix) ? path.substring(prefix.length()) : path).replace('.', '_'));
        return "idx_" + String.join("_", parts);
    }

    public List<String> getPaths() {
        return paths;
    }
}
