package com.servpp.sdk.basic;

import com.servpp.service.repository.SharedReadCaches.ProviderMissingException;

import com.servpp.sdk.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.lint.CompilerDiagnostics;
import java.nio.file.*;
import java.util.Map;

/** Basic edition worker. No account, quota, usage reporting or commercial provider dependency. */
public final class BasicCompilerWorker {
    public static void main(String[] args)throws Exception {
        var protocol=System.out;System.setOut(System.err);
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
            if(!java.util.Set.of("check","generate").contains(operation) || !JavaProjectWriter.isValidPackage(basePackage))throw new CompilationException("INVALID_ARGUMENT","Invalid compiler operation or package.");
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
            Path assets=staging.resolve(".spp-assets");
            boolean spring = request.path("target").asText().equals("spring-mybatis");
            boolean ts = request.path("target").asText().equals("ts-nest");
            boolean structured = request.path("diagnostics").asBoolean();
            var diagnostics = new DiagnosticReport(snapshot);
            try(var resources=SourceSnapshot.resources(source,snapshot,assets);
                var errors = structured ? CompilerDiagnostics.observe(diagnostics::add)
                        : CompilerDiagnostics.observeErrors(diagnostics::add)) {
                if (spring || ts) {
                    var parsed = GeneratorUtil.compileProject(snapshot.toFile(),
                            request.path("profile").isNull() ? null : request.path("profile").asText());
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
                } else GeneratorUtil.execute(snapshot.toFile(),staging.resolve("openapi").toFile(),staging.resolve("src/main/java").toFile(),basePackage,request.path("profile").isNull()?null:request.path("profile").asText(),parsed -> {
                    project.put("domainCount",parsed.getSppDomainMap().size());
                    long scenarios=parsed.getSppDomainMap().values().stream().flatMap(d -> d.getMapsOfClass().values().stream())
                        .filter(u -> u instanceof com.servpp.lang.models.SppScenario && u.isReal()).count();
                    project.put("scenarioCount",scenarios);
                }, structured ? (domain, finding) -> diagnostics.add(com.servpp.lang.lint.RepairDiagnostic.warning(
                        domain, finding, request.path("strict").asBoolean())) : null);
            } catch (ProviderMissingException failure) {
                throw new CompilationException(ProviderMissingException.CODE, failure.getMessage());
            } catch (Exception failure) {
                if (!structured) throw failure;
                diagnostics.failed(failure);
            }
            if (structured) diagnostics.write(staging.resolve(".diagnostics.json"));
            else if (diagnostics.hasErrors()) throw new org.apache.maven.plugin.MojoFailureException("Compiler reported errors.");
            SourceSnapshot.remove(snapshot);if(Files.exists(assets))SourceSnapshot.remove(assets);
            if(operation.equals("generate") && !spring && !ts) {
                String release = request.path("releaseVersion").asText();
                new JavaProjectWriter().write(staging, basePackage, release, java.util.List.of());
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
        protocol.println(json.writeValueAsString(response));System.exit(status);
    }
    /** Prints the failure and its whole cause chain so compiler diagnostics are not hidden behind the generic response. */
    private static void reportFailure(Throwable failure){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()==cause?null:cause.getCause())
            System.err.println(cause.getClass().getSimpleName()+": "+cause.getMessage());
    }
}
