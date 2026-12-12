package com.servpp.service.repository;

import java.util.List;
import java.util.Map;

/** Test fixture (NGR S3): a write rule for {@link TestWriteSession}. */
public record TestWriteRule(Operation operation, int argumentIndex, String objectType,
                                   List<String> keyPaths, VersionCheck versionCheck, ArgumentProjection projection,
                                   Map<String, BlankKey> blankKeys) {
    public TestWriteRule(Operation operation, int argumentIndex, String objectType,
                               List<String> keyPaths, VersionCheck versionCheck, ArgumentProjection projection) {
        this(operation, argumentIndex, objectType, keyPaths, versionCheck, projection, Map.of());
    }
    public TestWriteRule(Operation operation, int argumentIndex, String objectType,
                               List<String> keyPaths, VersionCheck versionCheck) {
        this(operation, argumentIndex, objectType, keyPaths, versionCheck, null);
    }

    public record ArgumentProjection(Class<?> rowType, Map<String, String> fields, boolean requiresPerformer) {
        public ArgumentProjection(Class<?> rowType, Map<String, String> fields) {
            this(rowType, fields, false);
        }

        public ArgumentProjection {
            fields = Map.copyOf(fields);
        }
    }
    public enum Operation { INSERT, INSERT_IF_ABSENT, UPDATE, UPSERT, DELETE }
    public record VersionCheck(int expectedArgumentIndex, String expectedPath, String proposedPath, boolean advanceVersion) {
        public VersionCheck(int expectedArgumentIndex, String expectedPath, String proposedPath) {
            this(expectedArgumentIndex, expectedPath, proposedPath, false);
        }
    }
    public TestWriteRule { keyPaths = List.copyOf(keyPaths); blankKeys = Map.copyOf(blankKeys); }
}
