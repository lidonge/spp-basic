package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.sdk.CompilationException;
import com.servpp.sdk.LocalCompiler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/** Offline CLI using only the public compiler and basic runtime. */
public final class Main {
    private static final String RELEASE_VERSION = releaseVersion();
    public static void main(String[] arguments)throws Exception {
        var protocol=System.out;System.setOut(System.err);
        var json = new ObjectMapper();
        int status = 0;
        boolean running = arguments.length > 0 && arguments[0].equals("run");
        boolean lines = arguments.length > 0 && arguments[0].equals("check")
                && containsPair(arguments, "--format", "json");
        try {
            if (arguments.length > 0 && arguments[0].equals("test"))
                System.exit(SppTestCommand.run(arguments, protocol));
            if (arguments.length > 0 && arguments[0].equals("trace"))
                System.exit(SppTraceCommand.run(arguments, protocol));
            var result = run(arguments);
            if (lines) {
                if (result.containsKey("progress"))
                    System.err.println("Analysis progress " + json.writeValueAsString(result.get("progress")));
                var diagnostics = (com.fasterxml.jackson.databind.JsonNode) result.get("diagnostics");
                var counts = new HashMap<String,Integer>();
                for (var d : diagnostics) counts.merge(d.path("code").asText(), 1, Integer::sum);
                for (var d : diagnostics) {
                    ((com.fasterxml.jackson.databind.node.ObjectNode)d).put("count", counts.get(d.path("code").asText()));
                    protocol.println(json.writeValueAsString(d));
                }
                if (Boolean.FALSE.equals(result.get("checked"))) status = 2;
            } else if (result.containsKey("page")) {
                protocol.print(result.get("page"));
            } else {
                protocol.println(json.writeValueAsString(Map.of("ok", true, "result", result)));
                if (result.get("failures") instanceof List<?> failures && !failures.isEmpty()) status = 2;
            }
        } catch (Exception failure) {
            String code = failure instanceof CompilationException known ? known.code() : "COMPILATION_FAILED";
            status = failure instanceof CompilationException ? 2 : 1;
            String message = Objects.toString(failure.getMessage(), "Compilation failed.");
            if (running) {
                protocol.println("FAIL " + message);
                System.exit(status);
            }
            Object error = lines ? com.servpp.lang.lint.RepairDiagnostic.error(code, "", 0, 0, message,
                    "Check the command arguments and source directory.")
                    : Map.of("ok", false, "error", Map.of("code", code, "message", message));
            protocol.println(json.writeValueAsString(error));
        }
        System.exit(status);
    }

    private static boolean containsPair(String[] args, String option, String value) {
        for (int i = 1; i < args.length; i++) if (args[i-1].equals(option) && args[i].equals(value)) return true;
        return false;
    }

    static Map<String,Object> run(String[] arguments)throws Exception {
        if(arguments.length==0 || Arrays.equals(arguments,new String[]{"--help"})) {
            var info=new LinkedHashMap<>(version());
            info.put("usage", "spp test [--unit|--functional] [--file FILE] [--name NAME] [--java-frames]"
                    + " | spp run [--verbose] [--source DIR] [--verifier FILE] [--package NAME] [--profile NAME] [--environment NAME]"
                    + " | spp trace diff A B | spp-basic explain CODE | i18n extract --locale TAG [--source DIR]"
                    + " | calc deploy --url URL [--token-file FILE] [--insecure]"
                    + " | prefab deploy --url URL [--token-file FILE] [--insecure]"
                    + " | fix (--code CODE|--all-safe)"
                    + " | build --target spring-mybatis|ts|ts-nest --out DIR [--group-id NAME] [--tests DIR]"
                    + " | spp-basic check [--stage scenarios|model|flow|full] [--verbose] [--format json|text] [--source DIR]"
                    + " | spp-basic req --source DIR --lang zh|en --out FILE.md"
                    + " | <status|check|generate> [--format json|text] [--strict] [--allow-quantum-intercept] [--source DIR] [--output DIR]"
                    + " [--package NAME] [--profile NAME] [--environment NAME] [--timeout-seconds 1..120]");
            return info;
        }
        if(Arrays.equals(arguments,new String[]{"--version"}))return version();
        if(arguments[0].equals("status") && arguments.length==1)return version();
        if (arguments[0].equals("explain") && arguments.length == 2) {
            return Map.of("page", com.servpp.lang.lint.DiagnosticPages.explain(arguments[1])
                    .orElseThrow(() -> invalid("Unknown diagnostic code.")));
        }
        if (arguments[0].equals("i18n")) return I18nExtract.run(arguments);
        for (var extension : java.util.ServiceLoader.load(CliExtension.class))
            if (extension.command().equals(arguments[0])) return extension.run(arguments);
        if (Set.of("calc", "prefab").contains(arguments[0]))
            throw new CompilationException("EXTENSION_REQUIRED", arguments[0]
                    + " deploy publishes to QService and requires spp-distributed (QService tools) on the class path.");
        boolean build = arguments[0].equals("build");
        boolean fix = arguments[0].equals("fix");
        boolean running = arguments[0].equals("run");
        boolean checking = arguments[0].equals("check");
        boolean requirements = arguments[0].equals("req");
        if(!Set.of("check","generate","fix","build","run","req").contains(arguments[0]))throw invalid("Unknown command; use --help.");
        var options=new LinkedHashMap<String,String>();
        for(int i=1;i<arguments.length;i++) {
            String option=arguments[i];
            if (requirements && !Set.of("--source", "--lang", "--out").contains(option))
                throw invalid("Use req --source DIR --lang zh|en --out FILE.md.");
            if ((!checking && option.equals("--stage")) || (!requirements && option.equals("--lang")))
                throw invalid("Invalid option for this command.");
            if ((running || checking) && option.equals("--verbose") && options.putIfAbsent(option, "true") == null) continue;
            if ((option.equals("--strict") || option.equals("--allow-quantum-intercept") || (fix && option.equals("--all-safe"))) && options.put(option, "true") == null) continue;
            if ((option.equals("--format") && !arguments[0].equals("check")) || (option.equals("--code") && !fix))
                throw invalid("Invalid option for this command.");
            if (!build && !requirements && Set.of("--target", "--out", "--group-id", "--tests").contains(option))
                throw invalid("Use --target, --out, --group-id and --tests with build.");
            if ((!running && option.equals("--verifier")) || (running && option.equals("--output")))
                throw invalid("Invalid option for this command.");
            if(!Set.of("--verifier","--target","--out","--group-id","--tests","--format","--code","--source","--output","--package","--profile","--environment","--timeout-seconds","--stage","--lang").contains(option)
                    || options.containsKey(option) || i+1==arguments.length || arguments[i+1].startsWith("--"))
                throw invalid("Unknown, duplicate option or missing value.");
            options.put(option,arguments[++i]);
        }
        String requestedTarget = build ? options.getOrDefault("--target", "") : "runtime";
        String target = requestedTarget.equals("ts") ? "ts-nest" : requestedTarget;
        if (build && (!Set.of("spring-mybatis", "ts-nest").contains(target)
                || !options.containsKey("--out") || options.containsKey("--output")))
            throw invalid("Use build --target spring-mybatis, ts, or ts-nest with --out DIR.");
        String basePackage = options.getOrDefault("--package", "com.servpp.generated");
        String groupId = options.getOrDefault("--group-id", basePackage);
        if (build && !groupId.matches("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_-]+)*"))
            throw invalid("Choose a Maven group ID, such as com.example.");
        long seconds;
        try{seconds=Long.parseLong(options.getOrDefault("--timeout-seconds","120"));}
        catch(NumberFormatException invalid){throw invalid("Timeout must be an integer from 1 to 120 seconds.");}
        if(seconds<1 || seconds>120)throw invalid("Timeout must be an integer from 1 to 120 seconds.");
        var compiler=new LocalCompiler(Duration.ofSeconds(seconds),staging -> LocalCompiler.startWorker(
                BasicCompilerWorker.class, staging, build ? SpringJava.workerOptions() : java.util.List.of()));
        String format = options.getOrDefault("--format", "text");
        if (!Set.of("text","json").contains(format)) throw invalid("Choose text or json format.");
        String stage = options.getOrDefault("--stage", "full");
        if (!Set.of("scenarios", "model", "flow", "full").contains(stage))
            throw invalid("Choose scenarios, model, flow, or full for --stage.");
        String language = options.getOrDefault("--lang", "");
        if (requirements && (!Set.of("zh", "en").contains(language)
                || !options.containsKey("--source") || !options.containsKey("--out")))
            throw invalid("Use req --source DIR --lang zh|en --out FILE.md.");
        if (fix && options.containsKey("--code") == options.containsKey("--all-safe"))
            throw invalid("Choose exactly one of --all-safe and --code CODE.");
        if (fix && options.containsKey("--code") && com.servpp.lang.lint.DiagnosticPages.explain(options.get("--code")).isEmpty())
            throw invalid("Unknown diagnostic code.");
        Path source = Path.of(options.getOrDefault("--source","src/main/spp"));
        String profile = options.get("--profile");
        String environment = options.getOrDefault("--environment", System.getProperty("spp.environment", "develop"));
        var workerOptions = new LinkedHashMap<String, Object>(Map.of("releaseVersion", RELEASE_VERSION,
                "strict", options.containsKey("--strict") || Boolean.getBoolean("spp.lint.strict"),
                "allowQuantumIntercept", options.containsKey("--allow-quantum-intercept") || Boolean.getBoolean("spp.allowQuantumIntercept"),
                "diagnostics", fix || format.equals("json"), "target", target,
                "quietOptionalEnhancements", (running || checking) && !options.containsKey("--verbose"),
                "groupId", groupId, "tests", options.getOrDefault("--tests", "")));
        if (checking) workerOptions.put("stage", stage);
        if (requirements) workerOptions.put("language", language);
        if (running) {
            SppRunCommand.run(options.get("--verifier"), output ->
                    compiler.execute("generate", source, output, basePackage, profile, environment, workerOptions));
            return Map.of("page", "PASS" + System.lineSeparator());
        }
        SafeFix.Check check = () -> compiler.execute(fix ? "check" : build ? "generate" : arguments[0], source,
                Path.of(build || requirements ? options.get("--out") : options.getOrDefault("--output","target/spp-basic")),
                basePackage, profile, environment, workerOptions);
        var report = new LinkedHashMap<>(fix ? SafeFix.apply(source.toRealPath(), options.get("--code"), check) : check.run());
        report.put("edition","basic");return report;
    }
    private static Map<String,Object> version(){return Map.of("version",RELEASE_VERSION,"edition","basic","authorizationRequired",false);}
    private static String releaseVersion() {
        try (var edition = Main.class.getResourceAsStream("/spp-edition.json")) {
            return new ObjectMapper().readTree(edition).required("releaseVersion").asText();
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot read the CLI build version.", failure);
        }
    }

    private static CompilationException invalid(String message){return new CompilationException("INVALID_ARGUMENT",message);}
}
