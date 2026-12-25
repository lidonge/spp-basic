package com.servpp.sdk.testgen;

import org.w3c.dom.Element;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Builds and runs a scratch copy of a demo module with only the generated S++ tests, through the ordinary SDK
 * Maven goals (sppcompile + spptestcompile + surefire). The demo directory and its business source are read-only.
 */
final class Harness {
    /** Outcome of one test case: null message = passed. */
    record Result(String name, String message) {
        boolean passed() { return message == null; }
    }

    record Run(int exitCode, Map<String, Result> results, Path log) {
        boolean built() { return !results.isEmpty(); }
        List<String> failed() { return results.values().stream().filter(r -> !r.passed()).map(Result::name).toList(); }
    }

    private final Path demo;
    private final Path examplesPom;
    private final List<String> mavenArgs;
    private final long timeoutMinutes;

    Harness(Path demo, Path examplesPom, List<String> mavenArgs, long timeoutMinutes) {
        this.demo = demo;
        this.examplesPom = examplesPom;
        this.mavenArgs = mavenArgs;
        this.timeoutMinutes = timeoutMinutes;
    }

    /** Copies the demo's pom and main sources (not its tests or build output) to {@code target}. */
    void prepare(Path target) throws IOException {
        if (Files.exists(target)) delete(target);
        Files.createDirectories(target);
        copyTree(demo.resolve("src/main"), target.resolve("src/main"));
        String pom = Files.readString(demo.resolve("pom.xml"));
        if (!demo.resolve("pom.xml").equals(examplesPom.toAbsolutePath()))
            pom = pom.replaceFirst("<relativePath>[^<]*</relativePath>",
                    java.util.regex.Matcher.quoteReplacement("<relativePath>" + examplesPom.toAbsolutePath() + "</relativePath>"));
        pom = pom.replace("<goal>sppdebug</goal>", "").replace("<goal>sppcoverage</goal>", "");
        if (!pom.contains("spptestcompile")) {           // a demo without native tests: wire them in the scratch copy only
            pom = pom.replaceFirst("<goal>sppcompile</goal>", "<goal>sppcompile</goal><goal>spptestcompile</goal>");
            if (!pom.contains("junit-jupiter"))
                pom = pom.replaceFirst("<dependencies>", "<dependencies>\n    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId>"
                        + "<version>5.10.2</version><scope>test</scope></dependency>\n    <dependency><groupId>org.junit.vintage</groupId>"
                        + "<artifactId>junit-vintage-engine</artifactId><version>5.10.2</version><scope>test</scope></dependency>");
        }
        Files.writeString(target.resolve("pom.xml"), pom);
        Files.createDirectories(target.resolve("src/test/spp"));
    }

    /** A cheap copy of a prepared project for one mutant: sources are copied, nothing else. */
    void cloneProject(Path base, Path target) throws IOException {
        if (Files.exists(target)) delete(target);
        Files.createDirectories(target);
        Files.copy(base.resolve("pom.xml"), target.resolve("pom.xml"));
        copyTree(base.resolve("src"), target.resolve("src"));
    }

    Run test(Path project, Path log) throws IOException, InterruptedException {
        delete(project.resolve("target/surefire-reports"));
        var command = new ArrayList<String>(List.of("mvn", "--batch-mode", "-q"));
        command.addAll(mavenRepositoryArgs(System.getProperties()));   // before mavenArgs: an explicit --maven-arg wins
        command.addAll(mavenArgs);
        command.addAll(List.of("test", "-Dtest=com.servpp.spptest.generated.SppTest_*", "-Dsurefire.failIfNoSpecifiedTests=false",
                "-Dsurefire.reportFormat=plain", "-DtrimStackTrace=true", "-DforkCount=1"));
        Process process = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            return new Run(-1, Map.of(), log);
        }
        return new Run(process.exitValue(), reports(project.resolve("target/surefire-reports")), log);
    }

    private static boolean announced;

    /** The inner Maven is a separate process: hand it the local repository this JVM was given (absolute; empty = unset). */
    static List<String> mavenRepositoryArgs(java.util.Properties jvm) {
        String value = jvm.getProperty("maven.repo.local");
        if (value == null || value.isBlank()) return List.of();
        String argument = "-Dmaven.repo.local=" + Path.of(value.strip()).toAbsolutePath();
        synchronized (Harness.class) {
            if (!announced) {
                announced = true;
                System.err.println("testgen: inner Maven uses " + argument);
            }
        }
        return List.of(argument);
    }

    static Map<String, Result> reports(Path directory) {
        var results = new LinkedHashMap<String, Result>();
        if (!Files.isDirectory(directory)) return results;
        try (Stream<Path> files = Files.list(directory)) {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            // surefire reports now carry S++ traces: one report can exceed the default 100,000 character entity limit
            factory.setAttribute("jdk.xml.maxGeneralEntitySizeLimit", "0");
            factory.setAttribute("jdk.xml.totalEntitySizeLimit", "0");
            for (Path path : files.filter(p -> p.getFileName().toString().matches("TEST-.*SppTest_.*\\.xml")).sorted().toList()) {
                var cases = factory.newDocumentBuilder().parse(path.toFile()).getElementsByTagName("testcase");
                for (int index = 0; index < cases.getLength(); index++) {
                    var test = (Element) cases.item(index);
                    Element failure = (Element) test.getElementsByTagName("failure").item(0);
                    if (failure == null) failure = (Element) test.getElementsByTagName("error").item(0);
                    String message = failure == null ? null : failure.getAttribute("message");
                    if (failure != null && (message == null || message.isEmpty())) message = failure.getTextContent();
                    results.put(test.getAttribute("name"), new Result(test.getAttribute("name"), message));
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot read surefire reports in " + directory, failure);
        }
        return results;
    }

    /** The {@code actual:} line of an S++ test failure, or null. */
    static String actual(String message) {
        if (message == null) return null;
        for (String line : message.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("actual:")) return trimmed.substring("actual:".length()).trim();
        }
        return null;
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path source : walk.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) Files.createDirectories(target);
                else Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    static void delete(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    static void write(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
    }
}
