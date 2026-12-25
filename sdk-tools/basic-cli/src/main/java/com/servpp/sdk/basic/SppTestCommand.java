package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Runs the native JUnit suites in the current Maven module. */
final class SppTestCommand {
    private SppTestCommand() { }

    static int run(String[] arguments, java.io.PrintStream report) throws Exception {
        var properties = options(arguments);
        if (!Files.isRegularFile(Path.of("pom.xml")))
            throw new CompilationException("INVALID_ARGUMENT", "Run spp test from the Maven module containing the S++ tests.");

        Path wrapper = Path.of("mvnw");
        String executable = Files.isExecutable(wrapper) ? "./mvnw" : "mvn";
        var command = new ArrayList<>(List.of(executable, "--batch-mode", "test",
                "-Dtest=com.servpp.spptest.generated.SppTest_*"));
        command.addAll(mavenRepositoryArgs(System.getProperties()));
        properties.forEach((name, value) -> command.add("-Dspp.test." + name + "=" + value));
        Path reports = Path.of("target", "surefire-reports");
        var previous = reportTimes(reports);
        int status = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT)
                .redirectOutput(ProcessBuilder.Redirect.INHERIT).start().waitFor();

        var current = reportTimes(reports);
        var reader = DocumentBuilderFactory.newInstance();
        reader.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        reader.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        reader.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        int passed = 0, skipped = 0, failed = 0;
        for (Path path : current.keySet().stream().sorted().toList()) {
            if (current.get(path).equals(previous.get(path))) continue;
            var cases = reader.newDocumentBuilder().parse(path.toFile()).getElementsByTagName("testcase");
            for (int index = 0; index < cases.getLength(); index++) {
                var test = (Element) cases.item(index);
                if (test.getElementsByTagName("skipped").getLength() > 0) {
                    skipped++;
                    continue;
                }
                Element failure = (Element) test.getElementsByTagName("failure").item(0);
                if (failure == null) failure = (Element) test.getElementsByTagName("error").item(0);
                if (failure == null) {
                    passed++;
                } else {
                    failed++;
                    report.println(test.getAttribute("name"));
                    report.println(failure.getAttribute("message"));
                }
            }
        }
        report.printf("S++ tests: %d passed, %d failed, %d skipped%n", passed, failed, skipped);
        if (status == 0 && passed + failed == 0) {
            report.println("No S++ tests matched the selection.");
            return 2;
        }
        return failed > 0 && status == 0 ? 1 : status;
    }

    /** The inner Maven is a separate process: hand it the local repository this JVM was given (absolute; empty = unset). */
    static List<String> mavenRepositoryArgs(java.util.Properties jvm) {
        String value = jvm.getProperty("maven.repo.local");
        if (value == null || value.isBlank()) return List.of();
        String argument = "-Dmaven.repo.local=" + Path.of(value.strip()).toAbsolutePath();
        System.err.println("spp test: inner Maven uses " + argument);
        return List.of(argument);
    }

    private static Map<Path, FileTime> reportTimes(Path reports) throws IOException {
        var times = new HashMap<Path, FileTime>();
        if (Files.isDirectory(reports)) {
            try (var files = Files.newDirectoryStream(reports, "TEST-com.servpp.spptest.generated.SppTest_*.xml")) {
                for (Path path : files) times.put(path, Files.getLastModifiedTime(path));
            }
        }
        return times;
    }

    private static Map<String, String> options(String[] arguments) throws CompilationException {
        var result = new java.util.LinkedHashMap<String, String>();
        for (int index = 1; index < arguments.length; index++) {
            String option = arguments[index];
            if (option.equals("--java-frames")) {
                if (result.putIfAbsent("javaFrames", "true") != null)
                    throw new CompilationException("INVALID_ARGUMENT", "Duplicate option " + option);
                continue;
            }
            if (option.equals("--unit") || option.equals("--functional")) {
                if (result.putIfAbsent("kind", option.substring(2)) != null)
                    throw new CompilationException("INVALID_ARGUMENT", "Choose at most one of --unit and --functional.");
                continue;
            }
            if (!option.equals("--file") && !option.equals("--name") || index + 1 == arguments.length
                    || arguments[index + 1].startsWith("--") || arguments[index + 1].isBlank())
                throw new CompilationException("INVALID_ARGUMENT", "Use spp test [--unit|--functional] [--file FILE] [--name NAME] [--java-frames].");
            String value = arguments[++index];
            if (result.putIfAbsent(option.substring(2), value) != null)
                throw new CompilationException("INVALID_ARGUMENT", "Duplicate option " + option);
            if (option.equals("--name") && value.length() > 2 && value.startsWith("/") && value.endsWith("/")) {
                try { Pattern.compile(value.substring(1, value.length() - 1)); }
                catch (PatternSyntaxException failure) {
                    throw new CompilationException("INVALID_ARGUMENT", "Invalid test-name pattern: " + failure.getDescription());
                }
            }
        }
        return result;
    }
}
