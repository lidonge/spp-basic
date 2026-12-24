package com.servpp.sdk.basic;

import com.servpp.service.repository.SharedReadCaches.ProviderMissingException;

import com.servpp.sdk.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.lint.CompilerDiagnostics;
import java.nio.file.*;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Basic edition worker. No account, quota, usage reporting or commercial provider dependency. */
public final class BasicCompilerWorker {
    public static void main(String[] args)throws Exception {
        System.setOut(System.err);
        Path resultFile=LocalCompiler.workerResultFile();
        if(resultFile==null){System.err.println("Compiler worker started without a result file.");System.exit(LocalCompiler.WORKER_NO_RESULT_FILE);}
        // An externally terminated CLI must not leave its generator running.
        ProcessHandle.current().parent().ifPresent(parent->parent.onExit().thenRun(()->System.exit(2)));
        var json=new ObjectMapper();int status=0;Map<String,Object> response;
        try {
            byte[] bytes=System.in.readNBytes(16385);
            if(args.length!=0 || bytes.length>16384)throw new CompilationException("WORKER_PROTOCOL","Invalid internal request.");
            var request=json.readTree(bytes);
            if(request==null || !request.isObject())throw new CompilationException("WORKER_PROTOCOL","Invalid internal request.");
            Path source=Path.of(request.path("source").asText()).toRealPath(),staging=Path.of(request.path("staging").asText());
            if(!Files.isDirectory(source))throw new CompilationException("INVALID_SOURCE","Source must be a directory.");
            String operation=request.path("operation").asText(),basePackage=request.path("basePackage").asText();
            if(!Set.of("check","generate","req").contains(operation) || !JavaProjectWriter.isValidPackage(basePackage))throw new CompilationException("INVALID_ARGUMENT","Invalid compiler operation or package.");
            String stage = request.path("stage").asText("full");
            if (!Set.of("scenarios", "model", "flow", "full").contains(stage))
                throw new CompilationException("INVALID_ARGUMENT", "Invalid analysis stage.");
            String language = request.path("language").asText();
            boolean requirements = operation.equals("req");
            if (requirements && !Set.of("zh", "en").contains(language))
                throw new CompilationException("INVALID_ARGUMENT", "Invalid requirements language.");
            if(operation.equals("generate") && Path.of(request.path("destination").asText()).getParent().toRealPath().startsWith(source))throw new CompilationException("INVALID_ARGUMENT","Output must be outside the source directory.");
            if(!request.path("environment").isTextual())throw new CompilationException("WORKER_PROTOCOL","Missing APP environment.");
            String environment=request.path("environment").asText();LocalCompiler.validateEnvironment(environment);
            System.setProperty("spp.environment",environment);
            System.setProperty("spp.lint.strict", Boolean.toString(request.path("strict").asBoolean()));
            System.setProperty("spp.allowQuantumIntercept", Boolean.toString(request.path("allowQuantumIntercept").asBoolean()));
            if (request.path("quietOptionalEnhancements").asBoolean())
                System.setProperty(com.servpp.generator.openapi.OpenApiGenerator.QUIET_OPTIONAL_ENHANCEMENTS, "true");
            Path snapshot=SourceSnapshot.capture(source,staging.resolve(".spp-input"));
            try(var files=Files.walk(snapshot)){if(files.noneMatch(path->path.toString().endsWith(".spp") && Files.isRegularFile(path)))throw new CompilationException("INVALID_SOURCE","Source contains no .spp files.");}
            var project=new java.util.LinkedHashMap<String,Object>();
            var storeAdapters = new java.util.TreeSet<String>();
            var readCaches=new java.util.TreeSet<String>();
            Path assets=staging.resolve(".spp-assets");
            boolean spring = request.path("target").asText().equals("spring-mybatis");
            boolean ts = request.path("target").asText().equals("ts-nest");
            boolean structured = request.path("diagnostics").asBoolean();
            var diagnostics = new DiagnosticReport(snapshot);
            java.util.function.BiConsumer<List<com.servpp.lang.lint.RedundancyLint.Source>,
                    com.servpp.lang.lint.RedundancyLint.Finding> lint = structured
                    ? (domain, finding) -> diagnostics.add(com.servpp.lang.lint.RepairDiagnostic.warning(
                            domain, finding, request.path("strict").asBoolean())) : null;
            try(var resources=SourceSnapshot.resources(source,snapshot,assets);
                var errors = structured ? CompilerDiagnostics.observe(diagnostics::add)
                        : CompilerDiagnostics.observeErrors(diagnostics::add)) {
                if (requirements || !stage.equals("full")) {
                    var parsed = GeneratorUtil.checkSpp(snapshot.toFile(), lint);
                    var analysis = new SourceAnalysis(parsed.project(), parsed.sources());
                    if (requirements) {
                        Files.writeString(staging.resolve(".requirements.md"), new RequirementsView(language.equals("zh")).render(analysis));
                    } else {
                        var progress = analysis.progress(stage);
                        project.put("progress", progress);
                        project.put("domainCount", analysis.domains().size());
                        project.put("scenarioCount", progress.scenariosDefined());
                        List<String> incomplete = analysis.incomplete(stage);
                        if (!incomplete.isEmpty()) {
                            if (structured) {
                                for (String message : incomplete)
                                    diagnostics.add(com.servpp.lang.lint.RepairDiagnostic.error("SPP_ANALYSIS_INCOMPLETE",
                                            "", 0, 0, message, "Complete the declarations for this analysis stage."));
                            } else {
                                throw new org.apache.maven.plugin.MojoFailureException("Analysis stage " + stage
                                        + " is incomplete:\n" + String.join("\n", incomplete));
                            }
                        }
                    }
                } else if (spring || ts) {
                    var parsed = GeneratorUtil.compileProject(snapshot.toFile(),
                            request.path("profile").isNull() ? null : request.path("profile").asText(),
                            spring && TargetEmitExtension.anyInlineSourceTransactions("spring-mybatis"));
                    String testOption = request.path("tests").asText();
                    Path tests = snapshot;
                    if (!testOption.isEmpty()) {
                        Path testSource = Path.of(testOption).toAbsolutePath().normalize();
                        if (!Files.isDirectory(testSource))
                            throw new CompilationException("INVALID_SOURCE", "Choose an existing .spptest directory.");
                        tests = SourceSnapshot.capture(testSource.toRealPath(), staging.resolve(".spp-tests"));
                    }
                    if (ts) new TsNestEmitter(staging).withEnvironment(environment).withSource(snapshot).emit(parsed.getSppDomainMap(), tests, project);
                    else {
                        new SpringProjectEmitter(staging, basePackage, request.path("groupId").asText())
                                .withSource(snapshot).withEnvironment(environment).emit(parsed, tests, project);
                        if (parsed.getSppDomainMap().values().stream()
                                .anyMatch(domain -> !domain.getRuleBlock().getWebServiceNames().isEmpty())) {
                            Path web = source.resolveSibling("resources").resolve("web");
                            if (Files.isDirectory(web, LinkOption.NOFOLLOW_LINKS)
                                    && web.toRealPath().equals(web)) {
                                SourceSnapshot.capture(web, staging.resolve("src/main/resources/static"));
                            }
                        }
                    }
                    if (!testOption.isEmpty()) SourceSnapshot.remove(tests);
                } else GeneratorUtil.executeInspected(snapshot.toFile(),staging.resolve("openapi").toFile(),staging.resolve("src/main/java").toFile(),basePackage,request.path("profile").isNull()?null:request.path("profile").asText(),(parsed, sources) -> {
                    project.put("domainCount",parsed.getSppDomainMap().size());
                    for (var domain : parsed.getSppDomainMap().values())
                        for (var store : domain.getRuleBlock().getAppQuantumStoreAdapters())
                            storeAdapters.add(store.getAdapterName());
                    for(var domain:parsed.getSppDomainMap().values())for(var group:domain.getRuleBlock().getAppTables())for(var table:group.getAppTableList())
                        if(table.getReadCache()!=null)readCaches.add(table.getReadCache());
                    long scenarios=parsed.getSppDomainMap().values().stream().flatMap(d -> d.getMapsOfClass().values().stream())
                        .filter(u -> u instanceof com.servpp.lang.models.SppScenario && u.isReal()).count();
                    project.put("scenarioCount",scenarios);
                    if (request.has("stage")) project.put("progress", new SourceAnalysis(parsed, sources).progress(stage));
                }, lint);
            } catch (ProviderMissingException failure) {
                throw new CompilationException(ProviderMissingException.CODE, failure.getMessage());
            } catch (Exception failure) {
                if (!structured) {
                    if (project.containsKey("progress"))
                        System.err.println("Analysis progress " + json.writeValueAsString(project.get("progress")));
                    throw failure;
                }
                diagnostics.failed(failure);
            }
            if (project.containsKey("progress"))
                json.writeValue(staging.resolve(".analysis-progress.json").toFile(), project.remove("progress"));
            if (structured) diagnostics.write(staging.resolve(".diagnostics.json"));
            else if (diagnostics.hasErrors()) throw new org.apache.maven.plugin.MojoFailureException("Compiler reported errors.");
            SourceSnapshot.remove(snapshot);if(Files.exists(assets))SourceSnapshot.remove(assets);
            if(operation.equals("generate") && !spring && !ts) {
                String release = request.path("releaseVersion").asText();
                // A table that names a shared read cache (caffeine or valkey) needs the optional adapter module on the project classpath.
                var runtime=new java.util.ArrayList<JavaProjectWriter.RuntimeDependency>();
                if(readCaches.contains("caffeine")||readCaches.contains("valkey"))runtime.add(new JavaProjectWriter.RuntimeDependency("com.servpp","appframe-cache",release));
                if (storeAdapters.contains("quantumService")
                        && com.servpp.service.extension.QuantumStoreAdapterFactory.find("quantumService").isPresent())
                    runtime.add(new JavaProjectWriter.RuntimeDependency("com.servpp.distributed", "qservice-client", release));
                new JavaProjectWriter().write(staging, basePackage, release, runtime);
                var provenance=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(staging.resolve("spp-generation.json").toFile());
                provenance.set("project",json.valueToTree(project));
                provenance.put("edition","basic");provenance.put("sdkRelease",release);provenance.put("environment",environment);
                if(request.path("profile").isTextual())provenance.put("physicalProfile",request.path("profile").asText());json.writerWithDefaultPrettyPrinter().writeValue(staging.resolve("spp-generation.json").toFile(),provenance);
            }
            response=Map.of("ok",true,"source",source.toString(),"environment",environment,"project",project);
        }
        catch(CompilationException failure){status=2;response=Map.of("ok",false,"code",failure.code(),"message",failure.getMessage());}
        catch(org.apache.maven.plugin.MojoFailureException | org.apache.maven.plugin.MojoExecutionException failure){reportFailure(failure);status=1;response=Map.of("ok",false,"code","COMPILATION_FAILED","message","Check local compiler diagnostics and source files.");}
        catch(Exception failure){reportFailure(failure);status=1;response=Map.of("ok",false,"code","COMPILATION_FAILED","message","Check local compiler diagnostics and source files.");}
        try{LocalCompiler.writeWorkerResult(resultFile,json.writeValueAsString(response));}
        catch(java.io.IOException failure){reportFailure(failure);System.exit(1);}
        System.exit(status);
    }
    /** Prints the failure and its whole cause chain so compiler diagnostics are not hidden behind the generic response. */
    private static void reportFailure(Throwable failure){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()==cause?null:cause.getCause())
            System.err.println(cause.getClass().getSimpleName()+": "+cause.getMessage());
    }
}
