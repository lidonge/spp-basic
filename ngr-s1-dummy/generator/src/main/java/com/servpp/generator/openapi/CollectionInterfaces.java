package com.servpp.generator.openapi;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppDomain;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;

/**
 * One generated interface per collection declaration that APP binds to an implementation class. The interface lists the
 * operations S++ semantics allow on the collection (inherited from {@code spp.lib.SppCollection}) typed to the element
 * and carries the binding; a user class implementing it (or extending a library class) is the implementation.
 */
final class CollectionInterfaces {
    private CollectionInterfaces() { }

    static void generate(SppDomain domain, File domainPath, String basePackage, String domainName,
                         Map<String, SppCompilationUnit> units) throws IOException {
        File directory = new File(domainPath, "collection");
        for (SppCompilationUnit unit : units.values()) {
            if (!(unit instanceof SppClass owner) || unit instanceof com.servpp.lang.models.SppService) continue;
            for (var field : owner.getSppFieldList()) {
                var binding = domain.boundCollection(field);
                if (binding == null || !(field.getType() instanceof SppClass element)) continue;
                String name = owner.getName() + Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1) + "Collection";
                String key = field.getArrayOrderKey();
                var descriptor = new StringBuilder(binding.implementation());
                binding.params().forEach((k, v) -> descriptor.append(';').append(k).append('=').append(v));
                String elementType = basePackage + "." + domainName + ".model." + element.getName();
                var out = new StringBuilder();
                out.append("package ").append(basePackage).append('.').append(domainName).append(".collection;\n\n");
                out.append("/**\n * ").append(owner.getName()).append('.').append(field.getName()).append(": ")
                        .append(element.getName()).append("[]")
                        .append(key == null ? "" : " ordered by " + key + (field.isArrayUnique() ? " unique" : ""))
                        .append(".\n * Bound by APP to ").append(binding.implementation()).append(".\n */\n");
                out.append("public interface ").append(name).append(" extends spp.lib.SppCollection<").append(elementType).append("> {\n");
                out.append("    String IMPLEMENTATION = \"").append(descriptor.toString().replace("\\", "\\\\").replace("\"", "\\\"")).append("\";\n");
                out.append("    boolean UNIQUE = ").append(field.isArrayUnique()).append(";\n");
                if (key != null) {
                    out.append("\n    /** The order key of a member. */\n");
                    out.append("    static Object orderKey(").append(elementType).append(" member) { return member.")
                            .append(NameUtil.getNameCall("x." + key).substring(2)).append("; }\n\n");
                    out.append("    /** The first member in order whose order key equals the given key, or null. */\n");
                    out.append("    default ").append(elementType).append(" findByKey(Object key) { return findByKey(key, ").append(name).append("::orderKey); }\n");
                }
                out.append("}\n");
                Files.createDirectories(directory.toPath());
                Files.writeString(new File(directory, name + ".java").toPath(), out.toString());
            }
        }
    }
}
