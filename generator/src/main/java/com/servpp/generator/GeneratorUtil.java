package com.servpp.generator;

import com.servpp.generator.db.DDLGenerator;
import com.servpp.generator.extension.GeneratorArtifactHook;
import com.servpp.lang.emit.native_.TransactionCoordinatorEmit;
import com.servpp.generator.openapi.MustacheClassWriter;
import com.servpp.generator.openapi.OpenApiGenerator;
import com.servpp.lang.AppCompiler;
import com.servpp.lang.lint.RedundancyLint;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.SppGeneralHandler;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import io.swagger.v3.core.util.Yaml;
import io.swagger.v3.oas.models.OpenAPI;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;

import java.io.*;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * @author lidong@date 2023-10-30@version 1.0
 */
public class GeneratorUtil {
    public static void main(String[] args) throws IOException, MojoExecutionException, MojoFailureException {
        if (args.length != 4) {
            throw new IllegalArgumentException(
                    "Usage: GeneratorUtil <source-directory> <yaml-directory> <java-directory> <base-package>");
        }
        execute(new File(args[0]), new File(args[1]), new File(args[2]), args[3]);
    }

    public static void execute(File sppSourceDirectory, File yamlOutputDirectory, File javaOutputDirectory,
                               String basePackage) throws MojoExecutionException, MojoFailureException {
        execute(sppSourceDirectory, yamlOutputDirectory, javaOutputDirectory, basePackage, null);
    }

    public static void execute(File sppSourceDirectory, File yamlOutputDirectory, File javaOutputDirectory,
                               String basePackage, String physicalProfile)
            throws MojoExecutionException, MojoFailureException {
        execute(sppSourceDirectory,yamlOutputDirectory,javaOutputDirectory,basePackage,physicalProfile,project -> {});
    }

    /** Inspect the parsed, selected project before any generated artifact is written. */
    public static void execute(File sppSourceDirectory, File yamlOutputDirectory, File javaOutputDirectory,
                               String basePackage, String physicalProfile, java.util.function.Consumer<SppProject> inspection)
            throws MojoExecutionException, MojoFailureException {
        execute(sppSourceDirectory, yamlOutputDirectory, javaOutputDirectory, basePackage, physicalProfile, inspection, null);
    }

    public static void execute(File sppSourceDirectory, File yamlOutputDirectory, File javaOutputDirectory,
                               String basePackage, String physicalProfile, java.util.function.Consumer<SppProject> inspection,
                               java.util.function.BiConsumer<List<RedundancyLint.Source>, RedundancyLint.Finding> diagnostics)
            throws MojoExecutionException, MojoFailureException {
        executeInspected(sppSourceDirectory, yamlOutputDirectory, javaOutputDirectory, basePackage, physicalProfile,
                (project, sources) -> inspection.accept(project), diagnostics);
    }

    @FunctionalInterface
    public interface SppInspection {
        void inspect(SppProject project, List<SppSource> sources);
    }

    public record SppSource(String path, SppParser.ProgramContext tree, SppCompiler compiler) {
        public String domain() { return tree.servicedomain().domainname().getText(); }
    }

    public static void executeInspected(File sppSourceDirectory, File yamlOutputDirectory, File javaOutputDirectory,
                               String basePackage, String physicalProfile, SppInspection inspection,
                               java.util.function.BiConsumer<List<RedundancyLint.Source>, RedundancyLint.Finding> diagnostics)
            throws MojoExecutionException, MojoFailureException {
        var compiled = compileProject(sppSourceDirectory, physicalProfile, true, inspection, diagnostics);
        var hooks = GeneratorArtifactHook.all();
        try (var selections = TransactionCoordinatorEmit.open(compiled.project(), hooks)) {
            generate(compiled, sppSourceDirectory, yamlOutputDirectory, javaOutputDirectory, basePackage, physicalProfile, hooks);
            selections.verifyWiring();
        }
    }

    private static void generate(CompiledProject compiled, File sppSourceDirectory, File yamlOutputDirectory,
                                 File javaOutputDirectory, String basePackage, String physicalProfile,
                                 List<GeneratorArtifactHook> generatorHooks) throws MojoExecutionException, MojoFailureException {
        var project = compiled.project();
        var domainHandlers = compiled.handlers();
        List<String> physicalSourceFileNames = physicalSourceFileNames(sppSourceDirectory, physicalProfile);
        URL ddlMustacheUrl = SppPlugin.class.getResource("/ddl.mustache");
        boolean multipleDomains = domainHandlers.size() > 1 || project.getSppDomainMap().values().stream()
                .anyMatch(domain -> !domain.getRuleBlock().getApplicationDeployments().isEmpty());
        if (multipleDomains) writeApplicationDeployments(project, javaOutputDirectory, basePackage);
        var catalogs = new java.util.LinkedHashMap<String, com.servpp.service.runtime.AppDdlCatalog>();
        var deployedServices = new java.util.LinkedHashMap<String, List<com.servpp.lang.models.SppService>>();
        for(ParseTreeListener parseTreeListener: domainHandlers.values()){
            SppGeneralHandler sppGeneralHandler = (SppGeneralHandler) parseTreeListener;
            SppDomain sppDomain = sppGeneralHandler.getSppDomain();
            DDLGenerator ddlGenerator = new DDLGenerator(sppDomain,null);
            List<String> mapperErrors = ddlGenerator.validateMapperDeclarations();
            if (!mapperErrors.isEmpty()) {
                throw new MojoFailureException("S++ transaction validation failed:\n"
                        + String.join("\n", mapperErrors));
            }
            try {
                OpenApiGenerator.createNumericCodegenConfiguration(sppDomain, yamlOutputDirectory);
                MustacheClassWriter.generateFile(ddlMustacheUrl,ddlGenerator,yamlOutputDirectory, multipleDomains ? "sql/" + sppDomain.getName() + "/ddl.sql" : "sql/ddl.sql");
                MybatisGenerator mybatisGenerator = new MybatisGenerator(sppDomain,ddlGenerator);
                mybatisGenerator.generateManager(GeneratorUtil.class.getResource("/mustache/mybatis/manager.mustache")
                        , javaOutputDirectory,basePackage);
                mybatisGenerator.generateMapper(GeneratorUtil.class.getResource("/mustache/mybatis/mapper.mustache")
                        ,javaOutputDirectory.getParentFile(),basePackage);
                var domainContext = new com.servpp.generator.extension.GeneratorArtifactHook.DomainContext(project,
                        sppDomain, ddlGenerator, javaOutputDirectory, new File(javaOutputDirectory.getParentFile(), "resources"),
                        yamlOutputDirectory, basePackage, multipleDomains);
                for (var hook : generatorHooks) {
                    try {
                        hook.generateDomain(domainContext);
                    } catch (IllegalStateException invalid) {
                        throw new MojoFailureException("S++ generation extension " + hook.getClass().getName()
                                + " failed for domain " + sppDomain.getName() + ":\n" + invalid.getMessage());
                    } catch (IOException | URISyntaxException | RuntimeException failure) {
                        throw failure;
                    } catch (Exception failure) {
                        throw new MojoExecutionException("S++ generation extension " + hook.getClass().getName()
                                + " failed for domain " + sppDomain.getName() + ".", failure);
                    }
                }

                deployedServices.put(sppDomain.getName(), openApi(sppDomain, sppGeneralHandler.getAntlrFile(), yamlOutputDirectory,
                        javaOutputDirectory, basePackage, ddlGenerator, physicalProfile, physicalSourceFileNames, multipleDomains, catalogs,
                        OpenApiGenerator.referenceCycles(project.getSppDomainMap().values())));
            } catch (URISyntaxException | IOException e) {
                throw new MojoExecutionException("Failed to generate S++ artifacts for domain "
                        + sppDomain.getName() + " from " + sppGeneralHandler.getAntlrFile() + ".", e);
            }

        }
        var deploymentMembers = new java.util.LinkedHashMap<String, com.servpp.lang.emit.native_.AppWiringEmit.Deployment>();
        try {
            // A consumer can query a player's table even when the provider was generated last.
            for (var domain : catalogs.keySet())
                RepositoryQueries.generate(project.getDomain(domain), catalogs, javaOutputDirectory, basePackage);
            // Deployment logic is compile-time: contract violations are generation errors, results become constants.
            java.nio.file.Path catalogRoot = new File(javaOutputDirectory.getParentFile(), "resources/META-INF/spp").toPath();
            for (var resolved : com.servpp.generator.deploy.DeploymentCompiler.resolve(catalogRoot,
                    multipleDomains ? null : project.getSppDomainMap().keySet().iterator().next(), !generatorHooks.isEmpty())) {
                deploymentMembers.put(resolved.name(), resolved);
                for (var domain : resolved.physicalByDomain().entrySet()) {
                    File target = catalogRoot.resolve("applications/" + resolved.name() + "/" + domain.getKey() + ".physical.properties").toFile();
                    java.nio.file.Files.createDirectories(target.getParentFile().toPath());
                    try (var output = new java.io.FileOutputStream(target)) {
                        storeStable(domain.getValue(), output, "Resolved PHY catalog of " + domain.getKey() + " in application " + resolved.name());
                    }
                }
            }
        } catch (IllegalStateException violation) {
            throw new MojoFailureException("S++ application deployment validation failed:\n" + violation.getMessage());
        } catch (IOException failure) {
            throw new MojoExecutionException("Failed to resolve the S++ application deployment.", failure);
        }
        try {
            for (String problem : com.servpp.lang.emit.native_.AppWiringEmit.emit(
                    project, deployedServices, javaOutputDirectory, basePackage, deploymentMembers))
                new org.apache.maven.plugin.logging.SystemStreamLog().warn(problem);
        } catch (IOException failure) {
            throw new MojoExecutionException("Failed to generate the S++ application classes.", failure);
        } catch (IllegalStateException violation) {
            throw new MojoFailureException("S++ application wiring failed:\n" + violation.getMessage());
        }
        var projectContext = new com.servpp.generator.extension.GeneratorArtifactHook.ProjectContext(project,
                javaOutputDirectory, yamlOutputDirectory, basePackage);
        for (var hook : generatorHooks) {
            try {
                hook.generateArtifacts(projectContext);
            } catch (Exception failure) {
                throw new MojoExecutionException("S++ generation extension " + hook.getClass().getName()
                        + " failed to write deployment artefacts.", failure);
            }
        }
    }

    /** Resolve and validate the shared front end without emitting the runtime backend. */
    public static SppProject compileProject(File source, String physicalProfile)
            throws MojoExecutionException, MojoFailureException {
        return compileProject(source, physicalProfile, false);
    }

    /** As {@link #compileProject(File, String)}; {@code inlineSourceTransactions} see {@link SppProject#isInlineSourceTransactions()}. */
    public static SppProject compileProject(File source, String physicalProfile, boolean inlineSourceTransactions)
            throws MojoExecutionException, MojoFailureException {
        return compileProject(source, physicalProfile, true,
                (project, sources) -> project.setInlineSourceTransactions(inlineSourceTransactions), null).project();
    }

    /** Resolve and validate business sources without reading deployment declarations or generating artifacts. */
    public static BusinessSources checkSpp(File source,
                                java.util.function.BiConsumer<List<RedundancyLint.Source>, RedundancyLint.Finding> diagnostics)
            throws MojoExecutionException, MojoFailureException {
        var compiled = compileProject(source, null, false, (project, sources) -> {}, diagnostics);
        return new BusinessSources(compiled.project(), compiled.sppSources());
    }

    public record BusinessSources(SppProject project, List<SppSource> sources) { }

    private record CompiledProject(SppProject project, java.util.Map<String, SppGeneralHandler> handlers,
                                   List<SppSource> sppSources) { }

    private static CompiledProject compileProject(File sppSourceDirectory, String physicalProfile, boolean deployment,
            SppInspection inspection,
            java.util.function.BiConsumer<List<RedundancyLint.Source>, RedundancyLint.Finding> diagnostics)
            throws MojoExecutionException, MojoFailureException {
        var parsed = parseProject(sppSourceDirectory, physicalProfile, deployment);
        var project = parsed.project();
        var sources = parsed.sources();
        var sppHandlers = parsed.handlers();
        var findings = RedundancyLint.analyze(sources, diagnostics);
        var log = new org.apache.maven.plugin.logging.SystemStreamLog();
        boolean strict = Boolean.getBoolean("spp.lint.strict");
        var counts = findings.stream().collect(java.util.stream.Collectors.groupingBy(
                RedundancyLint.Finding::code, java.util.stream.Collectors.counting()));
        String previousCode = "";
        for (var finding : findings) {
            if (!finding.code().equals(previousCode)) {
                previousCode = finding.code();
                String heading = previousCode + " (" + counts.get(previousCode) + ")";
                if (strict) log.error(heading); else log.warn(heading);
            }
            if (strict || RedundancyLint.ERROR_CODES.contains(finding.code())) log.error(finding.format());
            else log.warn(finding.format());
        }
        long hardErrors = findings.stream().filter(finding -> RedundancyLint.ERROR_CODES.contains(finding.code())).count();
        if (hardErrors > 0)
            throw new MojoFailureException("S++ participant rules reported " + hardErrors + " error(s); see the "
                    + String.join(", ", RedundancyLint.ERROR_CODES) + " findings above.");
        if (strict && diagnostics == null && !findings.isEmpty())
            throw new MojoFailureException("Strict redundancy checks reported " + findings.size() + " error(s).");
        if (deployment) {
            List<String> deploymentErrors = com.servpp.lang.models.DomainDeploymentValidator.validate(project);
            if (!deploymentErrors.isEmpty()) throw new MojoFailureException("S++ domain deployment validation failed:\n"
                    + String.join("\n", deploymentErrors));
        } else {
            List<String> businessErrors = com.servpp.lang.models.DomainDeploymentValidator.validateBusinessSources(project);
            if (!businessErrors.isEmpty()) throw new MojoFailureException("S++ domain validation failed:\n"
                    + String.join("\n", businessErrors));
        }

        inspection.inspect(project, List.copyOf(parsed.sppSources()));

        java.util.Set<String> reportedParticipantWarnings = new java.util.HashSet<>();
        // Split sources share one domain model; validate and emit that model once.
        // Standalone specs retain the final source basename; application specs use the domain name.
        java.util.Map<String, SppGeneralHandler> domainHandlers = new java.util.LinkedHashMap<>();
        sppHandlers.forEach((domain, handler) -> domainHandlers.put(domain.getName(), handler));
        // Resolve and validate every domain before any domain is generated: generation rewrites its domain's model
        // (table entities, default services), and a domain that plays or calls another must see that one as declared.
        for(ParseTreeListener parseTreeListener: domainHandlers.values()){
            SppGeneralHandler sppGeneralHandler = (SppGeneralHandler) parseTreeListener;
            SppDomain sppDomain = sppGeneralHandler.getSppDomain();
            sppDomain.dealAnnotations(sppDomain.getRuleBlock().getAppAnnotationList());
            sppDomain.checkSemanticFinally(sppGeneralHandler);
            List<String> validationErrors = deployment ? sppDomain.validateAppDeclarations() : sppDomain.validateSppDeclarations();
            if (!validationErrors.isEmpty()) {
                throw new MojoFailureException((deployment ? "S++ transaction validation failed:\n" : "S++ source validation failed:\n")
                        + String.join("\n", validationErrors));
            }
            for (String warning : sppDomain.unusedParticipantWarnings()) {
                if (reportedParticipantWarnings.add(sppDomain.getName() + ":" + warning)) {
                    modelWarning(sources, sppDomain.getName(), warning, "SPP_MODEL_WARNING");
                }
            }
            for (String warning : sppDomain.migrationWarnings()) {
                modelWarning(sources, sppDomain.getName(), warning, "SPP_MIGRATION_WARNING");
            }
            for (String warning : sppDomain.numericRoundingWarnings()) {
                modelWarning(sources, sppDomain.getName(), warning, "SPP_NUMERIC_ROUNDING");
            }
            if (!deployment) continue;
            // NGR S7: what the runtime used to log at start-up from app-semantic-migration.properties, located at its declaration.
            for (String warning : com.servpp.lang.models.NativeReadinessDiagnostics.appMigrationWarnings(sppDomain))
                modelWarning(sources, sppDomain.getName(), warning, "SPP_APP_MIGRATION");
            List<String> physicalCatalogErrors = sppDomain.validatePhysicalRuntimeCatalogGeneration();
            if (!physicalCatalogErrors.isEmpty()) {
                throw new MojoFailureException("S++ physical runtime catalog validation failed:\n"
                        + String.join("\n", physicalCatalogErrors));
            }
        }
        return new CompiledProject(project, domainHandlers, List.copyOf(parsed.sppSources()));
    }

    private record ParsedProject(SppProject project, List<RedundancyLint.Source> sources,
                                 java.util.Map<SppDomain, SppGeneralHandler> handlers, List<SppSource> sppSources) { }

    /** Reads the same sources as generation, including incomplete translation bundles. */
    public static SppProject readTranslationProject(File source, String physicalProfile)
            throws MojoExecutionException, MojoFailureException {
        var project = parseProject(source, physicalProfile, true).project();
        for (var domain : project.getSppDomainMap().values()) {
            domain.dealAnnotations(domain.getRuleBlock().getAppAnnotationList());
            if (!domain.getAppParseErrors().isEmpty())
                throw new MojoFailureException(String.join("\n", domain.getAppParseErrors()));
        }
        return project;
    }

    private static ParsedProject parseProject(File sppSourceDirectory, String physicalProfile, boolean deployment)
            throws MojoExecutionException, MojoFailureException {
        SppProject project = new SppProject();
        List<RedundancyLint.Source> sources = new ArrayList<>();
        SppPlugin.IAntlrCompiler parse = (file, model) -> {
            String name = file.getName();
            com.servpp.lang.AntlrCompiler compiler = name.endsWith(".spp") || name.endsWith(".enum")
                    ? new SppCompiler(file, model) : new AppCompiler(file, model);
            String path = sppSourceDirectory.toPath().relativize(file.toPath()).toString();
            return compiler.compile(tree -> sources.add(new RedundancyLint.Source(path, tree)));
        };
        var names = new com.servpp.lang.ParticipantNames();
        List<SppSource> sppFiles = new ArrayList<>();
        for (String suffix : List.of(".enum", ".spp")) {
            for (File file : sourceFiles(sppSourceDirectory, suffix, ignored -> true, Comparator.comparing(File::getName))) {
                var compiler = new SppCompiler(file, project);
                try {
                    var tree = compiler.parse();
                    names.add(tree);
                    String path = sppSourceDirectory.toPath().relativize(file.toPath()).toString();
                    sppFiles.add(new SppSource(path, tree, compiler));
                } catch (IOException failure) {
                    throw new MojoExecutionException("Failed to compile S++ source file " + file + ".", failure);
                }
            }
        }
        for (var source : sppFiles) source.compiler().declareParticipantTypes(source.tree());
        project.getSppDomainMap().values().forEach(domain -> domain.setSourceRoot(sppSourceDirectory.toPath()));
        java.util.Map<SppDomain, SppGeneralHandler> sppHandlers = new java.util.LinkedHashMap<>();
        for (var source : sppFiles) {
            var handler = source.compiler().compile(source.tree(), names);
            sources.add(new RedundancyLint.Source(source.path(), source.tree()));
            if (source.path().endsWith(".spp") || !deployment) {
                sppHandlers.put(handler.getSppDomain(), handler);
            }
        }
        sppHandlers.forEach((domain, handler) -> {
            domain.dealEntityToRoleMaps();
            domain.generateDefaultServices(handler);
        });
        if (deployment) {
            compileAppSources(sppSourceDirectory, project, sources);
            compileAntlr(sppSourceDirectory, project, ".rdb", parse);
            compilePhysicalAntlr(sppSourceDirectory, project, physicalProfile, parse);
        }
        return new ParsedProject(project, sources, sppHandlers, sppFiles);
    }

    private static final java.util.regex.Pattern MODEL_CODE = java.util.regex.Pattern.compile(
            "^\\[((?:SPP|APP)_[A-Z_0-9]+|CALC_BEFORE_QUANTUM)\\] (.*)$");

    private static void modelWarning(List<RedundancyLint.Source> sources, String domain, String warning, String code) {
        var matcher = MODEL_CODE.matcher(warning);
        String detail = warning;
        if (matcher.matches()) {
            code = matcher.group(1);
            detail = matcher.group(2);
        }
        String hint = switch (code) {
            case "SPP_UNUSED_PARTICIPANT" -> "Review callers and remove the unused participant from the service signature.";
            case "SPP_REDUNDANT_UNIQUE" -> "Remove unique from this primary-key lookup.";
            case "CALC_BEFORE_QUANTUM" -> "Compute before transaction { ... } and pass the results in.";
            default -> "Review the declaration and its deployment settings.";
        };
        new org.apache.maven.plugin.logging.SystemStreamLog().warn(domain + ": [" + code + "] " + detail);
        if (!com.servpp.lang.lint.CompilerDiagnostics.observed()) return;
        var location = java.util.regex.Pattern.compile("^(.+?):(\\d+):(\\d+)\\s+(.+)$").matcher(detail);
        if (location.matches()) {
            String message = location.group(4);
            com.servpp.lang.lint.CompilerDiagnostics.report(new com.servpp.lang.lint.RepairDiagnostic(code, "warning",
                    location.group(1), Integer.parseInt(location.group(2)), Integer.parseInt(location.group(3)),
                    message, message, code.equals("SPP_NUMERIC_ROUNDING") ? "Declare a rounding mode." : hint,
                    List.of(), List.of(), false));
            return;
        }
        String file = "";
        int line = 0, column = 0;
        for (var source : sources) {
            if (!(source.tree() instanceof com.servpp.lang.antlr.SppParser.ProgramContext spp)
                    || !spp.servicedomain().domainname().getText().equals(domain)) continue;
            for (var unit : spp.compilationUnits().compilationUnit()) {
                var definition = unit.scenario() != null ? unit.scenario().serviceDefinition()
                        : unit.atomicservice() != null ? unit.atomicservice().serviceDefinition() : null;
                if (definition == null) continue;
                var token = definition.Identifier().getSymbol();
                String name = com.servpp.lang.general.NameUtil.firstToLowerCase(token.getText(), true);
                if (detail.startsWith(name + ":") || detail.startsWith("Scenario " + name + " ")) {
                    file = source.path(); line = token.getLine(); column = token.getCharPositionInLine() + 1;
                    break;
                }
            }
            if (!file.isEmpty()) break;
            // "<Kind> <Name> ..." (e.g. APP migration warnings on a Role): the declaration token of that type.
            var declared = java.util.regex.Pattern.compile("^([A-Z][A-Za-z]*) ([A-Za-z_][A-Za-z0-9_]*)\\b.*", java.util.regex.Pattern.DOTALL).matcher(detail);
            if (declared.matches()) {
                org.antlr.v4.runtime.Token previous = null;
                for (var node : org.antlr.v4.runtime.tree.Trees.getDescendants(spp)) {
                    if (!(node instanceof org.antlr.v4.runtime.tree.TerminalNode terminal)) continue;
                    var token = terminal.getSymbol();
                    if (previous != null && previous.getText().equals(declared.group(1)) && token.getText().equals(declared.group(2))) {
                        file = source.path(); line = previous.getLine(); column = previous.getCharPositionInLine() + 1;
                        break;
                    }
                    previous = token;
                }
            }
            if (!file.isEmpty()) break;
        }
        com.servpp.lang.lint.CompilerDiagnostics.report(new com.servpp.lang.lint.RepairDiagnostic(code, "warning",
                file, line, column, detail, detail, hint, List.of(), List.of(), false));
    }

    private static void writeApplicationDeployments(SppProject project, File javaRoot, String basePackage) throws MojoExecutionException {
        var properties = new java.util.Properties();
        int index = 0;
        for (var domain : project.getSppDomainMap().values().stream().sorted(java.util.Comparator.comparing(SppDomain::getName)).toList()) {
            for (var application : domain.getRuleBlock().getApplicationDeployments().entrySet()) {
                String prefix = "application." + index++ + ".";
                properties.setProperty(prefix + "name", application.getKey());
                properties.setProperty(prefix + "entryDomain", domain.getName());
                // The typed entry point of this application (deploy-gen points the container ENTRYPOINT at it).
                properties.setProperty(prefix + "mainClass", basePackage + "." + com.servpp.lang.emit.native_.AppWiringEmit.className(application.getKey()));
                properties.setProperty(prefix + "domains", String.join(",", application.getValue()));
                var rules = domain.getRuleBlock();
                if (rules.getDeploymentEnvironment() != null) {
                    properties.setProperty(prefix + "environment", rules.getDeploymentEnvironment());
                    properties.setProperty(prefix + "transactionMode", rules.getDeploymentTransactionMode());
                    if (rules.getDefaultUpdateResource() != null) properties.setProperty(prefix + "transactionResource", rules.getDefaultUpdateResource());
                    if (rules.getDeploymentQuantumSystem() != null) properties.setProperty(prefix + "quantumSystem", rules.getDeploymentQuantumSystem());
                    if (rules.getDeploymentQuantumResource() != null) properties.setProperty(prefix + "quantumResource", rules.getDeploymentQuantumResource());
                }
            }
        }
        properties.setProperty("sourceDomains", String.join(",", project.getSppDomainMap().keySet().stream().sorted().toList()));
        properties.setProperty("application.count", Integer.toString(index));
        File destination = new File(javaRoot.getParentFile(), "resources/META-INF/spp/applications.properties");
        if (!destination.getParentFile().isDirectory() && !destination.getParentFile().mkdirs())
            throw new MojoExecutionException("Cannot create application catalog directory");
        try (var output = new java.io.FileOutputStream(destination)) {
            storeStable(properties, output, "Generated APP local application deployments");
        } catch (IOException failure) { throw new MojoExecutionException("Cannot write application deployments", failure); }
    }

    /**
     * Writes properties like {@link java.util.Properties#store} without the date stamp it puts on
     * the line after the comment, so equal sources generate byte-identical files (reproducible
     * jars). The comment must be a single line. Line separators are normalized to {@code \n}.
     */
    public static void storeStable(java.util.Properties properties, OutputStream output, String comment)
            throws IOException {
        if (comment == null || comment.isBlank() || comment.contains("\n") || comment.contains("\r")) {
            throw new IllegalArgumentException("comment must be a single non-blank line");
        }
        var buffer = new ByteArrayOutputStream();
        properties.store(buffer, comment);
        String[] lines = buffer.toString(java.nio.charset.StandardCharsets.ISO_8859_1).replace("\r\n", "\n").split("\n", -1);
        StringBuilder stable = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i == 1 && lines[i].startsWith("#")) continue; // the date line
            if (i == lines.length - 1 && lines[i].isEmpty()) break;
            stable.append(lines[i]).append('\n');
        }
        output.write(stable.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    private static List<ParseTreeListener> compilePhysicalAntlr(File sppSourceDirectory, SppProject sppProject,
                                                                String physicalProfile,
                                                                SppPlugin.IAntlrCompiler antlrCompiler)
            throws MojoExecutionException, MojoFailureException {
        boolean matchedProfile = physicalProfile == null || physicalProfile.isBlank()
                || hasMatchingPhysicalProfile(sppSourceDirectory, physicalProfile);
        // Shared environments are declared once and inherited from any file: register them all before any file is applied.
        for (File file : sourceFiles(sppSourceDirectory, ".phy", f -> matchesPhysicalProfile(f, physicalProfile),
                physicalFileComparator(physicalProfile))) {
            try {
                var compiler = new AppCompiler(file, sppProject);
                compiler.registerSharedEnvironments(compiler.parse());
            } catch (IOException e) {
                throw new MojoExecutionException("Failed to compile S++ source file " + file + ".", e);
            }
        }
        List<ParseTreeListener> listeners = compileAntlr(sppSourceDirectory, sppProject, ".phy",
                file -> matchesPhysicalProfile(file, physicalProfile),
                physicalFileComparator(physicalProfile), antlrCompiler);
        if (!matchedProfile) {
            throw new MojoFailureException("S++ physical profile " + physicalProfile
                    + " does not match any .phy file in " + sppSourceDirectory + ".");
        }
        return listeners;
    }

    private static boolean hasMatchingPhysicalProfile(File sourceDirectory, String profile)
            throws MojoExecutionException {
        return sourceFiles(sourceDirectory, ".phy", file -> matchesExplicitPhysicalProfile(file, profile),
                physicalFileComparator(profile)).length > 0;
    }

    private static boolean matchesPhysicalProfile(File file, String physicalProfile) {
        return com.servpp.lang.general.PhysicalProfiles.matches(file.getName(), physicalProfile);
    }

    private static boolean matchesExplicitPhysicalProfile(File file, String physicalProfile) {
        return com.servpp.lang.general.PhysicalProfiles.matchesExplicit(file.getName(), physicalProfile);
    }

    private static boolean isProfileQualifiedPhysicalFile(File file) {
        return com.servpp.lang.general.PhysicalProfiles.isQualified(file.getName());
    }

    private static List<String> physicalSourceFileNames(File sppSourceDirectory, String physicalProfile)
            throws MojoExecutionException {
        File[] files = sourceFiles(sppSourceDirectory, ".phy",
                file -> matchesPhysicalProfile(file, physicalProfile), physicalFileComparator(physicalProfile));
        List<String> names = new ArrayList<>();
        for (File file : files) {
            names.add(sppSourceDirectory.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/'));
        }
        return List.copyOf(names);
    }

    private static Comparator<File> physicalFileComparator(String physicalProfile) {
        if (physicalProfile == null || physicalProfile.isBlank()) {
            return Comparator.comparing(File::getName);
        }
        return Comparator
                .comparingInt((File file) -> matchesExplicitPhysicalProfile(file, physicalProfile) ? 1 : 0)
                .thenComparing(File::getName);
    }

    /**
     * Compiles all APP files of the source directory in two passes: first the table declarations of every file,
     * then everything else, so a scope or play resolves tables whatever the file names sort like and a domain's
     * tables and scope may be split over several files.
     */
    private static void compileAppSources(File sppSourceDirectory, SppProject sppProject,
                                          List<RedundancyLint.Source> sources) throws MojoExecutionException {
        record AppFile(File file, AppCompiler compiler, com.servpp.lang.antlr.AppParser.ProgramContext tree,
                       com.servpp.lang.general.app.AppGeneralHandler handler) { }
        List<AppFile> files = new ArrayList<>();
        for (File file : sourceFiles(sppSourceDirectory, ".app", ignored -> true, Comparator.comparing(File::getName))) {
            var compiler = new AppCompiler(file, sppProject);
            try {
                files.add(new AppFile(file, compiler, compiler.parse(), compiler.newHandler()));
            } catch (IOException e) {
                throw new MojoExecutionException("Failed to compile S++ source file " + file + ".", e);
            }
        }
        for (var source : files) source.compiler().walk(source.handler(), source.tree(), AppCompiler.Pass.TABLES);
        for (var source : files) {
            source.compiler().walk(source.handler(), source.tree(), AppCompiler.Pass.REST);
            sources.add(new RedundancyLint.Source(sppSourceDirectory.toPath().relativize(source.file().toPath()).toString(),
                    source.tree()));
        }
    }

    private static List<ParseTreeListener> compileAntlr(File sppSourceDirectory, SppProject sppProject, String suffix,
                                                        SppPlugin.IAntlrCompiler antlrCompiler)
            throws MojoExecutionException {
        return compileAntlr(sppSourceDirectory, sppProject, suffix, file -> true, antlrCompiler);
    }

    private static List<ParseTreeListener> compileAntlr(File sppSourceDirectory, SppProject sppProject, String suffix,
                                                        FileFilter extraFilter,
                                                        SppPlugin.IAntlrCompiler antlrCompiler)
            throws MojoExecutionException {
        return compileAntlr(sppSourceDirectory, sppProject, suffix, extraFilter,
                Comparator.comparing(File::getName), antlrCompiler);
    }

    private static List<ParseTreeListener> compileAntlr(File sppSourceDirectory, SppProject sppProject, String suffix,
                                                        FileFilter extraFilter, Comparator<File> fileComparator,
                                                        SppPlugin.IAntlrCompiler antlrCompiler)
            throws MojoExecutionException {
        File[] files = sourceFiles(sppSourceDirectory, suffix, extraFilter, fileComparator);
        List<ParseTreeListener> list = new ArrayList<>();
        for (File sppFile: files){
            try {
                ParseTreeListener parseTreeListener = antlrCompiler.parse(sppFile, sppProject);
                list.add(parseTreeListener);
            } catch (IOException e) {
                throw new MojoExecutionException("Failed to compile S++ source file " + sppFile + ".", e);
            }
        }
        return list;
    }


    /** Domains may live in subdirectories; keep the existing filename order with a stable path tie-break. */
    private static File[] sourceFiles(File directory, String suffix, FileFilter filter, Comparator<File> order)
            throws MojoExecutionException {
        if (directory == null || !directory.isDirectory())
            throw new MojoExecutionException("S++ source directory is not a readable directory: " + directory);
        try (var paths = java.nio.file.Files.walk(directory.toPath())) {
            return paths.filter(java.nio.file.Files::isRegularFile).map(java.nio.file.Path::toFile)
                    .filter(file -> file.getName().endsWith(suffix) && filter.accept(file))
                    .sorted(order.thenComparing(file -> directory.toPath().relativize(file.toPath()).toString()))
                    .toArray(File[]::new);
        } catch (IOException | java.io.UncheckedIOException failure) {
            throw new MojoExecutionException("Cannot list S++ source directory " + directory + ".", failure);
        }
    }


    private static List<com.servpp.lang.models.SppService> openApi(SppDomain sppDomain, File sppFile, File yamlOutPath,
                                File javaGenRoot, String basePackage,
                                DDLGenerator ddlGenerator, String physicalProfile,
                                List<String> physicalSourceFileNames, boolean multipleDomains,
                                java.util.Map<String, com.servpp.service.runtime.AppDdlCatalog> catalogs,
                                boolean referenceCycles) throws IOException, URISyntaxException {
        String domainName = sppDomain.getName();
        File domainPath = new File(new File(javaGenRoot, basePackage.replaceAll("\\.",File.separator)), domainName);
        if (!domainPath.exists())
            domainPath.mkdirs();
        OpenApiGenerator openApiGenerator = new OpenApiGenerator();
        if (multipleDomains) openApiGenerator.setCatalogNamespace(domainName);
        OpenAPI openAPI = openApiGenerator.generate(sppDomain,
                domainPath, basePackage);
//        Template template = Mustache.compiler().compile(new InputStreamReader(mustache));
        if(!yamlOutPath.exists())
            yamlOutPath.mkdirs();
        File outFile = new File(yamlOutPath, multipleDomains ? domainName + ".spp.yaml" : sppFile.getName() + ".yaml");
        PrintWriter out = null;
        try {
            out = new PrintWriter(new FileOutputStream(outFile));
            String yamlText = Yaml.pretty().writeValueAsString(openAPI);
            out.println(yamlText);
//            ObjectMapper mapper = new ObjectMapper(new YAMLFactory());
//            mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
//
//// Write object as YAML file
//            mapper.writeValue(outFile, openAPI);

            //            out = new PrintWriter(System.out);
//            out.println(CodeFormator.formatCode(template.execute(openAPI)));
        }finally {
            out.close();
        }
        // The native generators consume the typed envelopes above. The HTTP contract uses
        // operation-local projections without introducing new Java participant types.
        openApiGenerator.applyHttpRequestSchemas(sppDomain, openAPI);
        var http = yamlOutPath.toPath().resolve("http");
        java.nio.file.Files.createDirectories(http);
        java.nio.file.Files.writeString(http.resolve(outFile.getName()), Yaml.pretty().writeValueAsString(openAPI));
        openApiGenerator.createJavaSpringMustache(yamlOutPath, sppDomain.getProject() == null ? sppDomain.usesDateTime()
                : sppDomain.getProject().getSppDomainMap().values().stream().anyMatch(SppDomain::usesDateTime),
                referenceCycles);
        openApiGenerator.createServicesProperties(javaGenRoot);
        openApiGenerator.createCatalogClasses(sppDomain, javaGenRoot, basePackage);
        openApiGenerator.createPrefabArtifacts(sppDomain, javaGenRoot, basePackage);
        openApiGenerator.createPushGroupProjection(sppDomain, javaGenRoot);
        openApiGenerator.createPhysicalRuntimeProperties(sppDomain, javaGenRoot,
                physicalProfile, physicalSourceFileNames);
        File appDdl = openApiGenerator.createAppDdlProperties(ddlGenerator, javaGenRoot);
        try (var catalogInput = new java.io.FileInputStream(appDdl)) {
            var catalog = com.servpp.service.runtime.AppDdlCatalog.fromProperties(catalogInput);
            catalogs.put(sppDomain.getName(), catalog);
            RepositoryTableGenerator.generate(sppDomain, ddlGenerator, catalog, javaGenRoot, basePackage);
        }
        openApiGenerator.createRoleParticipantProperties(sppDomain, javaGenRoot);
        openApiGenerator.createAppSemanticMigrationProperties(sppDomain, javaGenRoot);
        return openApiGenerator.deploymentServices();
    }
}
