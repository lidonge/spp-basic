package com.servpp.generator.extension;

import com.servpp.generator.db.DDLGenerator;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.app.AppTable;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Optional;
import com.servpp.lang.spi.TransactionCoordinator;

/**
 * Generation supplied by a closed module (for example the TCC Try/Confirm/Cancel code of spp-distributed or the
 * hosted push sources of the QService client). Base generation has no dependency on hooks; hooks are found through
 * {@link ServiceLoader} on the generator's class path. Business S++ and APP/PHY are compiled unchanged.
 */
public interface GeneratorArtifactHook extends TransactionCoordinator.Provider {
    /** Claim only supported explicit PHY selections. Native and absent selectors never reach this hook. */
    @Override default Optional<TransactionCoordinator> transactionCoordinator(TransactionCoordinator.Backend backend) {
        return Optional.empty();
    }

    /** Where one domain is being generated. */
    record DomainContext(SppProject project, SppDomain domain, DDLGenerator ddl, File javaOutputDirectory,
                         File resourcesDirectory, File yamlOutputDirectory, String basePackage,
                         boolean multipleDomains) {
        /** The SQL file of this domain under the YAML output directory, for example {@code sql/<domain>/x.sql}. */
        public File sqlFile(String name) {
            return new File(yamlOutputDirectory, multipleDomains ? "sql/" + domain.getName() + "/" + name : "sql/" + name);
        }
    }

    /** Where the whole project has been generated. */
    record ProjectContext(SppProject project, File javaOutputDirectory, File yamlOutputDirectory, String basePackage) { }

    /**
     * Inside generation of one domain, after the DDL and MyBatis artefacts and before the OpenAPI/Java service
     * generation. A failure is reported as a generation error of the domain.
     */
    default void generateDomain(DomainContext context) throws Exception { }

    /**
     * Whether the DDL keeps the quantum field {@code field} of {@code table} as an ordinary column of the domain
     * table (for example a TCC store whose quantum value lives next to its APP {@code @reserved} column).
     */
    default boolean quantumColumnInTable(SppDomain domain, AppTable table, String field) { return false; }

    /** After every domain: deployment artefacts (Compose/Helm, hosted push packages). */
    default void generateArtifacts(ProjectContext context) throws Exception { }

    /** The hooks on the class path. */
    static List<GeneratorArtifactHook> all() {
        List<GeneratorArtifactHook> hooks = new ArrayList<>();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = GeneratorArtifactHook.class.getClassLoader();
        for (var hook : ServiceLoader.load(GeneratorArtifactHook.class, loader)) hooks.add(hook);
        if (hooks.isEmpty() && loader != GeneratorArtifactHook.class.getClassLoader())
            for (var hook : ServiceLoader.load(GeneratorArtifactHook.class, GeneratorArtifactHook.class.getClassLoader()))
                hooks.add(hook);
        return hooks;
    }
}
