package com.servpp.generator.deploy;

import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.RoleParticipantPlan;
import java.util.*;
import java.util.stream.Collectors;

/** Validates APP take declarations and resolves storage columns during generation. */
final class RoleKeys {
    List<RoleParticipantPlan> parse(Properties properties) {
        int planCount = parseInt(properties.getProperty("roleParticipant.count", "0"),
                "roleParticipant.count");
        List<RoleParticipantPlan> plans = new ArrayList<>();
        for (int index = 0; index < planCount; index++) {
            String prefix = "roleParticipant." + index + ".";
            String roleType = catalogProperty(properties, prefix + "roleType");
            if (roleType == null || roleType.isBlank()) {
                continue;
            }
            List<String> performerTypes = configuredPathList(properties.getProperty(prefix + "performerTypes"));
            int performerCount = parseInt(properties.getProperty(prefix + "performerCount",
                    String.valueOf(performerTypes.size())), prefix + "performerCount");
            boolean jointPerformer = parseBooleanProperty(properties, prefix + "jointPerformer",
                    performerCount > 1);
            validateGeneratedRoleParticipantShape(prefix, performerTypes, performerCount, jointPerformer);
            plans.add((new RoleParticipantPlan(
                    roleType,
                    catalogProperty(properties, prefix + "roleTableName"),
                    catalogProperty(properties, prefix + "mapperName"),
                    performerTypes,
                    configuredPathList(properties.getProperty(prefix + "performerKeyPaths")),
                    configuredPathList(properties.getProperty(prefix + "roleKeyPaths")),
                    roleSourceKeyPaths(properties, prefix),
                    compatRoleKeyPaths(properties, prefix),
                    configuredPathList(properties.getProperty(prefix + "platformColumns")),
                    parseBooleanProperty(properties, prefix + "performerKeyComplete",
                            parseBooleanProperty(properties, prefix + "complete")),
                    parseBooleanProperty(properties, prefix + "roleKeyComplete",
                            parseBooleanProperty(properties, prefix + "complete")),
                    parseBooleanProperty(properties, prefix + "complete"),
                    performerCount,
                    jointPerformer,
                    catalogProperty(properties, prefix + "participationKind"),
                    catalogProperty(properties, prefix + "binding"))));
        }
        return List.copyOf(plans);
    }

    private void validateGeneratedRoleParticipantShape(String prefix, List<String> performerTypes,
                                                       int performerCount, boolean jointPerformer) {
        int actualPerformerCount = performerTypes == null ? 0 : performerTypes.size();
        if (performerCount != actualPerformerCount) {
            throw new IllegalStateException("Generated APP semantic migration catalog " + prefix
                    + "performerCount must match performerTypes size " + actualPerformerCount
                    + ", but was " + performerCount + ".");
        }
        boolean expectedJointPerformer = performerCount > 1;
        if (jointPerformer != expectedJointPerformer) {
            throw new IllegalStateException("Generated APP semantic migration catalog " + prefix
                    + "jointPerformer must be " + expectedJointPerformer
                    + " when performerCount is " + performerCount + ", but was " + jointPerformer + ".");
        }
    }

    private List<String> roleSourceKeyPaths(Properties properties, String prefix) {
        String configured = properties.getProperty(prefix + "roleSourceKeyPaths");
        if (configured != null) {
            return configuredPathList(configured);
        }
        boolean roleKeyComplete = parseBooleanProperty(properties, prefix + "roleKeyComplete",
                parseBooleanProperty(properties, prefix + "complete"));
        return roleKeyComplete
                ? configuredPathList(properties.getProperty(prefix + "roleKeyPaths"))
                : List.of();
    }

    private List<String> compatRoleKeyPaths(Properties properties, String prefix) {
        String configured = properties.getProperty(prefix + "compatRoleKeyPaths");
        return configured == null
                ? configuredPathList(properties.getProperty(prefix + "roleKeyPaths"))
                : configuredPathList(configured);
    }

    private String catalogProperty(Properties properties, String key) {
        String value = properties.getProperty(key);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private boolean parseBooleanProperty(Properties properties, String key) {
        String value = properties.getProperty(key);
        return value != null && parseBooleanPropertyValue(value, key);
    }

    private boolean parseBooleanProperty(Properties properties, String key, boolean defaultValue) {
        String value = properties.getProperty(key);
        return value == null ? defaultValue : parseBooleanPropertyValue(value, key);
    }

    private boolean parseBooleanPropertyValue(String value, String key) {
        String normalized = value.trim();
        if ("true".equalsIgnoreCase(normalized)) {
            return true;
        }
        if ("false".equalsIgnoreCase(normalized)) {
            return false;
        }
        throw new IllegalStateException("Generated APP semantic migration catalog " + key
                + " must be true or false, but was " + value);
    }

    private int parseInt(String value, String label) {
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 0) {
                throw new IllegalStateException("Generated APP semantic migration catalog " + label
                        + " must be non-negative, but was " + value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Generated APP semantic migration catalog " + label
                    + " must be a number", e);
        }
    }
    private List<String> configuredPathList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return List.copyOf(values);
    }
    List<String> repositoryColumns(AppDdlCatalog.Table table, List<String> repositoryPaths) {
        if (table == null || repositoryPaths == null || repositoryPaths.isEmpty()) {
            return List.of();
        }
        List<String> columns = new ArrayList<>();
        for (String path : repositoryPaths) {
            Optional<String> column = columnForPath(table, path);
            if (column.isEmpty()) {
                return List.of();
            }
            columns.add(column.orElseThrow());
        }
        return List.copyOf(columns);
    }

    private Optional<String> columnForPath(AppDdlCatalog.Table table, String path) {
        String relativePath = normalizeRepositoryPath(path, table.businessType());
        String normalizedPath = normalizeColumnPath(relativePath);
        String normalizedUnderscorePath = normalizeColumnPath(relativePath == null ? "" : relativePath.replace(".", "_"));
        for (AppDdlCatalog.Column column : table.columns()) {
            String normalizedColumn = normalizeColumnPath(column.name());
            if (normalizedColumn.equals(normalizedPath) || normalizedColumn.equals(normalizedUnderscorePath)) {
                return Optional.of(column.name());
            }
        }
        return Optional.empty();
    }

    private String normalizeColumnPath(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }



    List<String> normalizeRepositoryPaths(List<String> paths, String objectType) {
        return paths.stream()
                .map(path -> normalizeRepositoryPath(path, objectType))
                .toList();
    }

    private String normalizeRepositoryPath(String path, String objectType) {
        String prefix = objectType + ".";
        if (path != null && path.startsWith(prefix)) {
            return path.substring(prefix.length());
        }
        return path;
    }

    boolean samePaths(List<String> left, List<String> right) {
        return left.size() == right.size()
                && left.stream().map(this::canonicalRepositoryPath)
                .collect(Collectors.toCollection(LinkedHashSet::new))
                .equals(right.stream().map(this::canonicalRepositoryPath)
                        .collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    private String canonicalRepositoryPath(String path) {
        return path == null ? "" : path.replace(".", "").replace("_", "").toLowerCase(Locale.ROOT);
    }
}
