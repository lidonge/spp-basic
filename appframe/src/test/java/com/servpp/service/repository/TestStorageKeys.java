package com.servpp.service.repository;

import java.util.*;

/** Test fixture (NGR S3): run-time key path resolution for the catalog-built test tables; the generator resolves them for generated tables. */
final class TestStorageKeys {
    private TestStorageKeys() { }
    public static String path(Object value, String key) { return path(value,key,null); }
    public static String path(Object value, String key,com.servpp.service.runtime.AppDdlCatalog catalog) {
        String prefix = value.getClass().getSimpleName() + ".";
        if (key.startsWith(prefix)) key = key.substring(prefix.length());
        if (key.contains(".")) return key;
        String nativeKey = key;
        List<String> path = new ArrayList<>(); Object current = value;
        {
            var direct = Arrays.stream(com.servpp.service.ngr.ModelFacts.properties(value))
                    .filter(property -> property.equalsIgnoreCase(nativeKey)).findFirst();
            if (direct.isPresent()) return direct.get();
            String[] segments=key.split("_");
            for (int index=0;index<segments.length;index++) {
                String segment=segments[index];
                if (current == null) throw new IllegalStateException("PARTICIPANT_IDENTITY_OWNER_REQUIRED");
                var role=catalog==null?null:catalog.roleStorage().get(current.getClass().getSimpleName());
                String remaining=String.join("_",Arrays.copyOfRange(segments,index,segments.length));
                if(role!=null && role.independent() && role.primaryKey().equalsIgnoreCase(remaining)) {
                    path.add("@storageIdentity");return String.join(".",path);
                }
                var properties = com.servpp.service.ngr.ModelFacts.properties(current);
                var property = Arrays.stream(properties).filter(candidate -> candidate.equalsIgnoreCase(segment))
                        .findFirst().orElseThrow(() -> new IllegalStateException("PARTICIPANT_IDENTITY_COLUMN_UNMAPPED: " + segment));
                path.add(property); current = ObjectPropertyAccess.read(current,property);
            }
            return String.join(".",path);
        }
    }
}
