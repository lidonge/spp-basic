package com.servpp.sdk;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class LocalCompiler {
    public static final Duration DEFAULT_EXECUTION_TIME=Duration.ofSeconds(120);
    public static final Duration MAX_EXECUTION_TIME=Duration.ofSeconds(3600);
    private final Duration limit;
    private final WorkerLauncher launcher;

    @FunctionalInterface public interface WorkerLauncher { Process start(Path staging)throws IOException; }
    public LocalCompiler(Duration limit,WorkerLauncher launcher) {
        if(limit==null || limit.isNegative() || limit.isZero() || limit.compareTo(MAX_EXECUTION_TIME)>0)
            throw new IllegalArgumentException("Execution limit must be positive and at most 3600 seconds.");
        this.limit=limit;this.launcher=Objects.requireNonNull(launcher);
    }
    /**
     * Worker protocol (internal, between a CLI and its compiler worker JVM; not a user setting). The result JSON travels
     * in a file, never on stdout: the JVM writes its own log lines (-Xlog output, hsperfdata warnings) to fd 1 and
     * System.setOut cannot intercept them. The parent passes the file as -Dspp.worker.result=<absolute path> and
     * discards the worker's stdout; the worker publishes through {@link #writeWorkerResult}. A worker started
     * without the property exits with {@link #WORKER_NO_RESULT_FILE} before reading stdin.
     */
    public static final int WORKER_NO_RESULT_FILE=3;
    static final String RESULT_FILE=".worker-result.json";

    /** The file the worker must write its result to, or null when the parent did not name one. */
    public static Path workerResultFile() {
        String path=System.getProperty("spp.worker.result");
        return path==null || path.isEmpty()?null:Path.of(path);
    }

    /** Publishes a worker result: UTF-8, written beside the target and moved into place atomically; nothing is left behind. */
    public static void writeWorkerResult(Path file,String json)throws IOException {
        Path temporary=file.resolveSibling(file.getFileName()+".tmp");
        try {
            Files.write(temporary,json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static Process startWorker(Class<?> workerClass,Path staging)throws IOException {
        return startWorker(workerClass, staging, List.of());
    }

    public static Process startWorker(Class<?> workerClass, Path staging, List<String> jvmOptions) throws IOException {
        String javaExecutable=Path.of(System.getProperty("java.home"),"bin","java").toString();
        String own;
        try{own=Path.of(workerClass.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();}
        catch(java.net.URISyntaxException invalid){throw new IOException("Cannot locate the compiler worker.",invalid);}
        var command = new ArrayList<>(List.of(javaExecutable));
        command.addAll(jvmOptions);
        // Lint limits and every rule level (-Dspp.rule.<RULE>=warning|error) must reach the worker that compiles.
        var forwarded = new java.util.TreeSet<String>(List.of("spp.lint.maxParticipants", "spp.lint.maxCalculateStatements", "spp.lint.maxNesting"));
        for (String key : System.getProperties().stringPropertyNames()) if (key.startsWith("spp.rule.")) forwarded.add(key);
        for (String key : forwarded) {
            String value = System.getProperty(key);
            if (value != null) command.add("-D" + key + "=" + value);
        }
        command.add("-Dspp.worker.result="+staging.toAbsolutePath().resolve(RESULT_FILE));
        command.addAll(List.of("-cp", own + java.io.File.pathSeparator + System.getProperty("java.class.path"), workerClass.getName()));
        return new ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }
    public Map<String,Object> execute(String operation,Path source,Path output,String basePackage,String profile,
                                      String environment,Map<String,?> workerOptions)throws Exception {
        if(!Set.of("check","generate","req").contains(operation))throw new CompilationException("INVALID_ARGUMENT","Unknown compiler operation.");
        validateEnvironment(environment);
        long deadline=System.nanoTime()+limit.toNanos();
        if(Thread.currentThread().isInterrupted())throw new CompilationException("CANCELLED","Conversion cancelled.");
        if(!JavaProjectWriter.isValidPackage(basePackage))throw new CompilationException("INVALID_ARGUMENT","Provide a dotted Java base package.");
        String release=Objects.toString(workerOptions.get("releaseVersion"),"1.0-SNAPSHOT");
        Path destination=output.toAbsolutePath().normalize();
        if(operation.equals("generate")) {
            if(Files.exists(destination,LinkOption.NOFOLLOW_LINKS))throw new CompilationException("OUTPUT_EXISTS","Output already exists; choose a new directory.");
            if(destination.getParent()==null)throw new CompilationException("INVALID_ARGUMENT","Choose an output directory below a parent.");
            Files.createDirectories(destination.getParent());
            if(Files.isSymbolicLink(destination.getParent()))throw new CompilationException("INVALID_ARGUMENT","Output parent must not be a symbolic link.");
            destination=destination.getParent().toRealPath().resolve(destination.getFileName());
        }
        Path staging=operation.equals("generate")?Files.createTempDirectory(destination.getParent(),".spp-sdk-"):Files.createTempDirectory("spp-sdk-check-");
        Process worker=null;Thread shutdown=null;boolean interrupted=false;
        try {
            remaining(deadline);worker=launcher.start(staging);Process active=worker;
            shutdown=new Thread(()->{stop(active);try{deleteTree(staging);}catch(IOException failed){System.err.println("Interrupted SDK staging cleanup requires local inspection.");}},"spp-worker-shutdown");Runtime.getRuntime().addShutdownHook(shutdown);
            var request=new LinkedHashMap<String,Object>(workerOptions);request.put("operation",operation);request.put("source",source.toAbsolutePath().normalize().toString());request.put("staging",staging.toString());request.put("destination",destination.toString());request.put("basePackage",basePackage);request.put("profile",profile);request.put("environment",environment);request.put("releaseVersion",release);
            byte[] payload=new ObjectMapper().writeValueAsBytes(request);
            if(payload.length>16384)throw new CompilationException("INVALID_ARGUMENT","Compiler request metadata exceeds its size limit.");
            // A JVM stuck before reading stdin must not block the caller outside the execution deadline.
            var delivered=java.util.concurrent.CompletableFuture.runAsync(()->{
                try(var pipe=active.getOutputStream()){pipe.write(payload);}
                catch(IOException failure){throw new java.io.UncheckedIOException(failure);}
            });
            try{delivered.get(remaining(deadline),TimeUnit.NANOSECONDS);}
            catch(java.util.concurrent.TimeoutException expired){throw timeout();}
            catch(java.util.concurrent.ExecutionException failed){throw new IOException("Cannot deliver the local compiler request.",failed);}
            if(!worker.waitFor(remaining(deadline),TimeUnit.NANOSECONDS))throw timeout();
            remaining(deadline);
            Path workerResult=staging.resolve(RESULT_FILE);
            if(!Files.isRegularFile(workerResult,LinkOption.NOFOLLOW_LINKS) || Files.size(workerResult)>16384)throw new IOException("Compiler worker returned no bounded result (exit "+worker.exitValue()+").");
            var report=new ObjectMapper().readTree(Files.readString(workerResult));Files.delete(workerResult);
            if(worker.exitValue()!=0 || !report.path("ok").asBoolean()) {
                if(report.path("code").asText().equals("COMPILATION_FAILED"))throw new org.apache.maven.plugin.MojoExecutionException("Check local compiler diagnostics and source files.");
                String code=report.path("code").asText();if(!code.matches("[A-Z][A-Z_]{0,63}"))throw new IOException("Invalid compiler worker result.");
                throw new CompilationException(code,report.path("message").asText());
            }
            if(!report.path("project").isObject())throw new IOException("Compiler worker did not report project inspection.");
            if (operation.equals("req")) {
                publishRequirements(staging.resolve(".requirements.md"), destination);
                return Map.of("output", destination.toString(), "language", workerOptions.get("language"));
            }
            if (operation.equals("check")) {
                var result = new LinkedHashMap<String, Object>();
                if (Boolean.TRUE.equals(workerOptions.get("diagnostics"))) {
                    var structured = readReport(staging.resolve(".diagnostics.json"));
                    result.put("checked", !structured.path("failed").asBoolean());
                    result.put("diagnostics", structured.path("diagnostics"));
                    result.put("hashes", structured.path("hashes"));
                } else {
                    result.put("checked", true);
                    result.put("source", report.path("source").asText());
                    result.put("releaseVersion", release);
                    result.put("environment", environment);
                    result.put("project", report.path("project"));
                }
                Path progress = staging.resolve(".analysis-progress.json");
                if (Files.exists(progress, LinkOption.NOFOLLOW_LINKS)) result.put("progress", readReport(progress));
                return result;
            }
            // Serialize SDK publishers of the same destination. Only a completed tree is made visible.
            Path lock=destination.getParent().resolve(".spp-publish-"+fingerprint(destination.toString())+".lock");
            if(Files.isSymbolicLink(lock))throw new CompilationException("INVALID_ARGUMENT","Output lock must not be a symbolic link.");
            try(var channel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                FileLock held;
                try{held=channel.tryLock();}catch(OverlappingFileLockException busy){held=null;}
                if(held==null)throw new CompilationException("OUTPUT_BUSY","Another SDK process is publishing this output.");
                try(var acquired=held) {
                    remaining(deadline);
                    if(Files.exists(destination,LinkOption.NOFOLLOW_LINKS))throw new CompilationException("OUTPUT_EXISTS","Output already exists; choose a new directory.");
                    try{Files.move(staging,destination,StandardCopyOption.ATOMIC_MOVE);}
                    catch(AtomicMoveNotSupportedException unsupported){throw new CompilationException("ATOMIC_OUTPUT_UNSUPPORTED","Choose a local filesystem supporting atomic directory publication.");}
                }
            }
            List<String> artifacts;
            if ("spring-mybatis".equals(workerOptions.get("target"))) {
                artifacts = new ArrayList<>(List.of("pom.xml", "src/main/java", "src/main/resources", "README.md"));
                if (report.path("project").path("testCount").asInt() > 0) artifacts.add("src/test/java");
            } else if ("ts-nest".equals(workerOptions.get("target"))) {
                artifacts = new ArrayList<>(List.of("package.json", "package-lock.json", "tsconfig.json",
                        "schema.sql", "openapi.json", "src", "README.md"));
                if (report.path("project").path("testCount").asInt() > 0) artifacts.add("test");
            } else {
                artifacts = List.of("pom.xml", "src/main/java", "src/main/resources", "openapi", "spp-generation.json");
            }
            return Map.of("generated",true,"output",destination.toString(),"releaseVersion",release,"environment",environment,"project",report.path("project"),"artifacts",artifacts);
        }catch(InterruptedException cancelled){interrupted=true;throw new CompilationException("CANCELLED","Conversion cancelled.");}
        finally {
            if(worker!=null)stop(worker);
            if(shutdown!=null)try{Runtime.getRuntime().removeShutdownHook(shutdown);}catch(IllegalStateException closing){/* JVM shutdown owns the hook. */}
            try{deleteTree(staging);}finally{if(interrupted)Thread.currentThread().interrupt();}
        }
    }

    private static com.fasterxml.jackson.databind.JsonNode readReport(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 64L * 1024 * 1024)
            throw new IOException("Missing or oversized compiler report: " + path.getFileName());
        return new ObjectMapper().readTree(path.toFile());
    }

    private static void publishRequirements(Path report, Path destination) throws IOException {
        if (!Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The requirements report was not generated.");
        if (destination.getParent() == null) throw new IOException("Choose an output file below a parent directory.");
        Files.createDirectories(destination.getParent());
        Path temporary = Files.createTempFile(destination.getParent(), ".spp-req-", ".tmp");
        try {
            Files.copy(report, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
    public static void validateEnvironment(String environment)throws CompilationException {
        if(environment==null || environment.isEmpty() || !Character.isJavaIdentifierStart(environment.codePointAt(0))
                || !environment.codePoints().allMatch(Character::isJavaIdentifierPart))
            throw new CompilationException("INVALID_ARGUMENT","Choose an APP environment identifier, such as develop or testing.");
    }
    private static String fingerprint(String value) {
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static long remaining(long deadline)throws CompilationException {long left=deadline-System.nanoTime();if(left<=0)throw timeout();return left;}
    private static CompilationException timeout(){return new CompilationException("COMPILATION_TIMEOUT","Conversion exceeded its execution limit; no new output was published. Reduce the input or retry on a faster environment.");}
    private static void stop(Process worker) {
        if(!worker.isAlive())return;
        worker.descendants().forEach(ProcessHandle::destroyForcibly);worker.destroyForcibly();
        try{if(!worker.waitFor(5,TimeUnit.SECONDS))throw new IllegalStateException("Compiler worker did not terminate.");}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }
    private static void deleteTree(Path directory)throws IOException {
        if(!Files.exists(directory,LinkOption.NOFOLLOW_LINKS))return;
        try(var files=Files.walk(directory)){for(Path entry:files.sorted(Comparator.reverseOrder()).toList())Files.delete(entry);}
    }
}
