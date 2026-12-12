package com.servpp.service.repository;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The generated stored forms of one domain's APP tables; the generator lists the registries in META-INF/spp/repo-tables.list. */
public interface TableRegistry {
    String LIST = "META-INF/spp/repo-tables.list";

    List<TableOps> tables();

    /** Instantiates every listed registry (a fixed list of generated classes) and gathers their tables. */
    static List<TableOps> load(ClassLoader loader) {
        var all = new ArrayList<TableOps>();
        try {
            var lists = loader.getResources(LIST);
            while (lists.hasMoreElements()) {
                try (var in = lists.nextElement().openStream()) {
                    for (String name : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                        if (name.isBlank()) continue;
                        all.addAll(((TableRegistry) Class.forName(name.trim(), true, loader).getConstructor().newInstance()).tables());
                    }
                }
            }
        } catch (IOException | ReflectiveOperationException failure) {
            throw new IllegalStateException("PERSISTENCE_TABLES_NOT_LOADED", failure);
        }
        return all;
    }
}
