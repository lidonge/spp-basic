package com.servpp.sdk.basic;

import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.SppScenario;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Runs both standalone emitters after the same compilation of one corpus unit. */
public final class TsCoverageScan {
    public static void main(String[] args) throws IOException {
        if (args.length != 3) throw new IllegalArgumentException("Usage: TsCoverageScan LABEL SOURCE OUT_TSV");
        String label = args[0];
        Path source = Path.of(args[1]);
        Path output = Path.of(args[2]);
        Path temporary = Files.createTempDirectory(output.toAbsolutePath().getParent(), "emit-");
        try (var out = new PrintWriter(Files.newBufferedWriter(output))) {
            scan(label, source, temporary, out);
        } finally {
            try (var files = Files.walk(temporary)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        System.exit(0);
    }

    private static void scan(String label, Path source, Path temporary, PrintWriter out) {
        com.servpp.lang.models.SppProject project;
        String selectedEnvironment;
        try {
            selectedEnvironment = environment(source);
            System.setProperty("spp.environment", selectedEnvironment);
            project = GeneratorUtil.compileProject(source.toFile(), null);
        } catch (Exception failure) {
            line(out, label, "both", "COMPILE_FAIL", 1, message(failure));
            return;
        }
        var names = new TreeSet<String>();
        for (var domain : project.getSppDomainMap().values()) {
            for (var unit : domain.getMapsOfClass().values())
                if (unit instanceof SppScenario scenario) names.add(domain.getName() + "." + scenario.getName());
        }
        line(out, label, "both", "SCENARIOS", names.size(), String.join(",", names));

        // Spring's offline diagnostic mode still lowers all constructs after a recoverable error.
        var spring = new TreeMap<String, Integer>();
        try {
            new SpringProjectEmitter(null, "com.example.inventory", "com.example",
                    diagnostic -> spring.merge(diagnostic, 1, Integer::sum))
                    .withSource(source).withEnvironment(selectedEnvironment).emit(project, source, new TreeMap<>());
        } catch (Exception failure) {
            spring.merge("EMIT_EXCEPTION " + message(failure), 1, Integer::sum);
        }
        if (spring.isEmpty()) line(out, label, "spring-mybatis", "OK", 0, "");
        else spring.forEach((diagnostic, count) -> line(out, label, "spring-mybatis", "DIAG", count, diagnostic));

        // ts-nest currently reports the first unsupported construct in each unit.
        try {
            Path emptyTests = Files.createDirectory(temporary.resolve("tests"));
            new TsNestEmitter(temporary.resolve("nest")).withEnvironment(selectedEnvironment).emit(project.getSppDomainMap(), emptyTests, new TreeMap<>());
            line(out, label, "ts-nest", "OK", 0, "");
        } catch (CompilationException failure) {
            line(out, label, "ts-nest", "DIAG", 1, message(failure));
        } catch (Exception failure) {
            line(out, label, "ts-nest", "DIAG", 1, "EMIT_EXCEPTION " + message(failure));
        }
    }

    private static String environment(Path source) throws IOException {
        if (Files.isRegularFile(source.resolve(".environment")))
            return Files.readString(source.resolve(".environment")).trim();
        var environments = new LinkedHashSet<String>();
        var declaration = Pattern.compile("\\benvironment\\s+(\\w+)\\s*\\{");
        try (var files = Files.walk(source)) {
            for (var file : files.filter(path -> path.toString().endsWith(".app")).sorted().toList()) {
                declaration.matcher(Files.readString(file)).results().forEach(match -> environments.add(match.group(1)));
            }
        }
        for (String preferred : List.of("testing", "develop", "dev"))
            if (environments.contains(preferred)) return preferred;
        return environments.isEmpty() ? "develop" : environments.getFirst();
    }

    private static void line(PrintWriter out, String label, String target, String status, int count, String detail) {
        out.printf("%s\t%s\t%s\t%d\t%s%n", label, target, status, count, detail.replace('\n', ' ').replace('\t', ' '));
    }

    private static String message(Exception failure) {
        String message = Objects.toString(failure.getMessage(), "");
        return failure.getClass().getSimpleName() + ": " + message.substring(0, Math.min(400, message.length()));
    }
}
