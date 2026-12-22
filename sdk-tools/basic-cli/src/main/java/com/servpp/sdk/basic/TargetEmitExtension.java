package com.servpp.sdk.basic;

import com.servpp.lang.models.SppProject;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * A generator for an APP environment that the Community targets ({@code spring-mybatis}, {@code ts-nest}) do not
 * emit themselves, for example a multi-process deployment with several datasources. Found through
 * {@link ServiceLoader} on the compiler class path; Basic ships none.
 *
 * <p>The Community emitter lowers the business S++ as usual into {@link Context#output()}. An extension that
 * {@linkplain #claims claims} the environment then adds or replaces files there. Without an extension the Community
 * emitter reports {@code SPRING_TARGET_ENTERPRISE_REQUIRED} for such an environment. A claimed LOCAL environment must
 * produce the same output as Community.
 */
public interface TargetEmitExtension {
    /** One table as the Community emitter mapped it. */
    record Table(String domain, String name, String model, String mapper, List<String> keyColumns,
                 List<QuantumColumn> quantumColumns, String ddl) { }

    /** A quantum field stored as a column of its owning table. */
    record QuantumColumn(String attribute, String column, String sqlType) { }

    /** What the Community emitter knows after lowering: tables, applications and the settings it did not lower. */
    record Manifest(List<Table> tables, Map<String, List<String>> applications, List<String> enterpriseSettings,
                    String projectDdl) { }

    /** Where and what is being generated. */
    record Context(String target, String environment, SppProject project, Path output, String basePackage,
                   String groupId, Manifest manifest, Map<String, Object> report) { }

    String name();

    /** Whether this extension generates {@code target} for the settings found in the selected environment. */
    boolean claims(String target, String environment, List<String> enterpriseSettings);

    /** Opt into replacing the default ts-nest settlement for this PHY adapter. */
    default boolean supportsQuantumStore(String adapter) { return false; }

    /** The settlement helper accepts an independent group and provisions member positions at insertion. */
    default boolean supportsIndependentGroups() { return false; }

    /**
     * Collections bound in APP ({@code bind Owner.field implementation "..."}) are resident in the application
     * process: the extension's {@code SppMembers} provides {@code SppMembers.Book} and the {@code SppMembers.Books}
     * component, and the Spring emitter generates the typed holder {@code SppBooks} (one book per bound collection,
     * its key, order, copy, quantum fields and positions as generated code) instead of member and links SQL for those
     * collections. {@code false} (the default) keeps the Community storage, a binding only shaping reads.
     */
    default boolean residentBoundCollections() { return false; }

    /** Entry point accepting the explicit APP group name and a generated Runnable settlement. */
    default String hostedSettlementEntry() { return null; }

    /**
     * The static method, relative to the base package, that reads the committed values of quantum positions from the
     * external quantum store: {@code List<BigDecimal> read(String[] attributes, Object[] rows, Integer[] ordinals)},
     * one value per index, {@code null} where the attribute is {@code null}. When the extension names
     * one, the Spring reads of a quantum-owning table select no quantum column and every generated read (by key, for
     * update, repository and unique selects, cache hits and misses) takes the values from it; the extension then
     * reads no quantum value from a result set. {@code null} (the default) keeps the full-row selects.
     */
    default String quantumReadEntry() { return null; }

    /** Reuse the local request claim and final SQL callback while the extension handles external effects. */
    default boolean supportsLocalRequestClaims() { return false; }

    /**
     * The extension runs a mixed (SAGA) source transaction of {@code target} inline, in source order, and reverses
     * an independently committed stage when a later step fails; the native prepared-stage limits do not apply
     * (see {@code SppProject#isInlineSourceTransactions}).
     */
    default boolean inlineSourceTransactions(String target) { return false; }

    static boolean anyInlineSourceTransactions(String target) {
        return all().stream().anyMatch(extension -> extension.inlineSourceTransactions(target));
    }

    /** Runs after the Community emitter has written the project. A failure aborts the build with no output. */
    void emit(Context context) throws Exception;

    static List<TargetEmitExtension> all() {
        var found = new ArrayList<TargetEmitExtension>();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = TargetEmitExtension.class.getClassLoader();
        for (var extension : ServiceLoader.load(TargetEmitExtension.class, loader)) found.add(extension);
        return found;
    }

    static TargetEmitExtension claiming(String target, String environment, List<String> settings) {
        if (settings.isEmpty()) return null;
        for (var extension : all()) if (extension.claims(target, environment, settings)) return extension;
        return null;
    }
}
