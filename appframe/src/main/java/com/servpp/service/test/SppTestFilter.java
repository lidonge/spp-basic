package com.servpp.service.test;

/**
 * Selects tests from system properties: {@code spp.test.kind} (unit|functional), {@code spp.test.file} (file name
 * or substring) and {@code spp.test.name} (substring of the test name, or a regular expression between slashes).
 * Used by the lowered JUnit classes so that {@code spp test --unit|--functional|FILE|NAME} works under Maven.
 */
public final class SppTestFilter {
    private SppTestFilter() { }

    public static boolean selected(String kind, String file, String name) {
        String wantedKind = System.getProperty("spp.test.kind", "");
        if (!wantedKind.isBlank() && !wantedKind.equalsIgnoreCase(kind)) return false;
        String wantedFile = System.getProperty("spp.test.file", "");
        if (!wantedFile.isBlank() && !file.contains(wantedFile)) return false;
        String wantedName = System.getProperty("spp.test.name", "");
        if (wantedName.isBlank()) return true;
        if (wantedName.length() > 2 && wantedName.startsWith("/") && wantedName.endsWith("/"))
            return java.util.regex.Pattern.compile(wantedName.substring(1, wantedName.length() - 1)).matcher(name).find();
        return name.contains(wantedName);
    }
}
