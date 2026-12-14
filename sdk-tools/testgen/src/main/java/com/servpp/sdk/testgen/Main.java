package com.servpp.sdk.testgen;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * spp-testgen: rule-based test generation and mutation analysis for one S++ domain (C18 MVP).
 *
 * <pre>
 * spp-testgen list     --source DIR --domain D                      model summary, generable tests, mutants
 * spp-testgen generate --source DIR --domain D [--application A] --out FILE
 *                                                                   rule-derived tests (+ unrecorded probes)
 * spp-testgen run      --demo DIR [--examples-pom POM] --domain D --application A --work DIR
 *                      [--source DIR --environment ENV --limit 0] (for a generated Maven project)
 *                      [--jobs N] [--limit K] [--only M001,M002] [--maven-arg ARG]... [--timeout-minutes T]
 *                      [--resume LOG]   (reuse mutant states from an interrupted run's output)
 *                                                                   generate, record, validate, mutate, report
 * </pre>
 */
public final class Main {
    private Main() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) { usage(); System.exit(2); }
        var options = options(Arrays.copyOfRange(args, 1, args.length));
        switch (args[0]) {
            case "list" -> list(options);
            case "generate" -> generate(options);
            case "run" -> System.exit(run(options));
            default -> { usage(); System.exit(2); }
        }
    }

    private static void usage() {
        System.err.println("Usage: spp-testgen list|generate|run (see class comment of com.servpp.sdk.testgen.Main)");
    }

    private static Map<String, List<String>> options(String[] args) {
        var map = new LinkedHashMap<String, List<String>>();
        for (int index = 0; index < args.length; index++) {
            if (!args[index].startsWith("--") || index + 1 == args.length) throw new IllegalArgumentException("Bad option " + args[index]);
            map.computeIfAbsent(args[index].substring(2), k -> new ArrayList<>()).add(args[++index]);
        }
        return map;
    }

    private static String one(Map<String, List<String>> options, String name, String fallback) {
        var values = options.get(name);
        if (values == null) {
            if (fallback == null) throw new IllegalArgumentException("Missing --" + name);
            return fallback;
        }
        return values.get(values.size() - 1);
    }

    private static void list(Map<String, List<String>> options) throws Exception {
        var model = Model.load(Path.of(one(options, "source", null)), one(options, "domain", null),
                one(options, "environment", ""));
        var generator = new Generator(model).generate();
        var mutants = new Mutants(model).enumerate();
        for (var service : model.services.values()) {
            long count = generator.tests.stream().filter(t -> t.service.equals(service.name())).count();
            System.out.printf("%-10s %-40s params=%s tests=%d%n", service.kind(), service.name(),
                    service.params().stream().map(p -> p.name() + ":" + p.typeName() + "[]".repeat(p.type().array())).toList(), count);
        }
        generator.skipped.forEach(s -> System.out.println("skip " + s));
        mutants.mutants.forEach(m -> System.out.println(m.describe()));
        System.out.println("tests=" + generator.tests.size() + " mutants=" + mutants.mutants.size() + " " + Mutants.byOperator(mutants.mutants));
    }

    private static void generate(Map<String, List<String>> options) throws Exception {
        var model = Model.load(Path.of(one(options, "source", null)), one(options, "domain", null),
                one(options, "environment", ""));
        var generator = new Generator(model).generate();
        Harness.write(Path.of(one(options, "out", null)), Generator.render(model.domain.getName(),
                one(options, "application", ""), generator.tests, true).replace("application ;\n", ""));
        System.out.println("tests=" + generator.tests.size() + " skipped=" + generator.skipped.size());
    }

    // ------------------------------------------------------------------ the full pipeline
    private static int run(Map<String, List<String>> options) throws Exception {
        Instant began = Instant.now();
        Path demo = Path.of(one(options, "demo", null)).toAbsolutePath();
        Path work = Path.of(one(options, "work", null)).toAbsolutePath();
        String domain = one(options, "domain", null), application = one(options, "application", null);
        int jobs = Integer.parseInt(one(options, "jobs", "4"));
        int limit = Integer.parseInt(one(options, "limit", "100000"));
        Set<String> only = new LinkedHashSet<>(Arrays.asList(one(options, "only", "").split(",")));
        only.remove("");
        var harness = new Harness(demo, Path.of(one(options, "examples-pom", demo.resolve("pom.xml").toString())),
                options.getOrDefault("maven-arg", List.of()),
                Long.parseLong(one(options, "timeout-minutes", "15")));
        Path sourceRoot = Path.of(one(options, "source", demo.resolve("src/main/spp").toString())).toAbsolutePath();
        if (!sourceRoot.equals(demo.resolve("src/main/spp")) && limit != 0)
            throw new IllegalArgumentException("Use --limit 0 when validating a generated Maven project against external S++ sources.");
        var model = Model.load(sourceRoot, domain, one(options, "environment", ""));
        var generator = new Generator(model).generate();
        log("model: %d atomic services, %d candidate tests, %d skipped", model.services.size(), generator.tests.size(), generator.skipped.size());

        // 1. record and validate against the current (unmutated) build
        Path base = work.resolve("base");
        harness.prepare(base);
        Path suite = base.resolve("src/test/spp/generated.spptest");
        var keys = new ArrayList<String>();
        var disagreements = new LinkedHashMap<String, String>();
        var unrecorded = new LinkedHashMap<String, String>();
        var kept = new ArrayList<Generator.Test>();
        // Implicit calls (such as read-through of a played role) may first surface when the scenario executes.
        List<Generator.Test> todo = generator.tests;
        for (int round = 0; !todo.isEmpty(); round++) {
            keys.clear();
            Harness.write(suite, Generator.render(domain, application, todo, true, keys));
            var record = byKey(harness.test(base, work.resolve("record" + round + ".log")), keys);
            if (!record.built()) { log("record build failed, see %s", record.log()); return 1; }
            var retry = new ArrayList<Generator.Test>();
            for (var test : todo) {
                disagreements.remove(test.name);
                unrecorded.remove(test.name);
                String failure = null;
                var primary = record.results().get(test.probes.isEmpty() && !test.record ? test.name : test.name + " | probe outcome");
                if (primary != null && primary.message() != null) failure = primary.message();
                if (failure != null && test.form.equals("scenario")) {
                    var missing = java.util.regex.Pattern.compile("the scenario called (\\w+\\.\\w+)").matcher(failure);
                    if (missing.find() && generator.addFake(test, missing.group(1))) { retry.add(test); continue; }
                }
                if (test.probes.isEmpty() && !test.record) {
                    if (primary == null) { disagreements.put(test.name, "not reported"); continue; }
                    if (primary.passed()) kept.add(test); else disagreements.put(test.name, firstLines(primary.message()));
                    continue;
                }
                String actual = failure != null && failure.contains("expect rejected SPP_TESTGEN_PROBE")
                        ? Harness.actual(failure) : null;
                if (actual == null) { unrecorded.put(test.name, primary == null ? "not reported" : firstLines(primary.message())); continue; }
                if (actual.startsWith("rejected ")) actual = "rejected " + model.rejectionMember(actual.substring(9));
                if (!actual.equals("accepted") && !actual.matches("rejected [A-Za-z_][A-Za-z0-9_]*")) {   // a runtime error, not an outcome
                    unrecorded.put(test.name, actual.length() > 160 ? actual.substring(0, 160) : actual);
                    continue;
                }
                if (actual.startsWith("rejected")) { test.expectations.add("expect " + actual + ";"); kept.add(test); continue; }
                test.expectations.add("expect accepted;");
                for (String probe : test.probes) {
                    var probed = record.results().get(test.name + " | probe " + probe);
                    String value = probed == null ? null : Harness.actual(probed.message());
                    var type = model.resolve(model.services.get(test.service), probe);
                    if (value == null || value.equals("null") || value.equals("<absent>") || value.startsWith("{")) continue;
                    if (value.startsWith("[")) {
                        if (type == null || type.kind() != Model.Kind.DATE || !value.matches("\\[-?\\d+,\\d+,\\d+\\]")) continue;
                        value = Generator.literal(value);
                    }
                    if (type != null && type.kind() == Model.Kind.ENUM && value.startsWith("\"")) value = value.substring(1, value.length() - 1);
                    test.expectations.add("expect " + probe + " == " + value + ";");
                }
                kept.add(test);
            }
            todo = retry;
        }
        keys.clear();
        Harness.write(suite, Generator.render(domain, application, kept, false, keys));
        var check = byKey(harness.test(base, work.resolve("baseline.log")), keys);
        if (!check.built() || !check.results().keySet().containsAll(keys)) {
            log("baseline build did not run every generated test, see %s", check.log()); return 1;
        }
        if (!check.failed().isEmpty()) {
            log("baseline: %d generated tests fail on the unmutated build; dropping them", check.failed().size());
            for (String name : check.failed()) disagreements.put(name, firstLines(check.results().get(name).message()));
            var failed = Set.copyOf(check.failed());
            kept.removeIf(t -> failed.contains(t.name));
            keys.clear();
            Harness.write(suite, Generator.render(domain, application, kept, false, keys));
            check = byKey(harness.test(base, work.resolve("baseline2.log")), keys);
        }
        if (check.exitCode() != 0 || !check.results().keySet().containsAll(keys)) {
            log("baseline still failing, see %s", check.log()); return 1;
        }
        Files.copy(suite, work.resolve("generated.spptest"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        log("baseline: %d generated tests pass (%d disagreements, %d unrecorded)", kept.size(), disagreements.size(), unrecorded.size());

        // 2. mutation analysis
        final List<String> finalKeys = List.copyOf(keys);
        var all = new Mutants(model).enumerate().mutants;
        var selected = all.stream().filter(m -> only.isEmpty() || only.contains(m.id())).limit(limit).toList();
        Set<String> covered = new LinkedHashSet<>();
        kept.forEach(t -> { if (model.services.containsKey(t.service)) covered.add(t.service); });
        Map<String, String> status = new ConcurrentHashMap<>();
        Map<String, List<String>> killers = new ConcurrentHashMap<>();
        // --resume LOG: reuse mutant states logged by an interrupted run of the same suite and mutant list
        for (String resume : options.getOrDefault("resume", List.of())) {
            var line = java.util.regex.Pattern.compile("^\\[testgen\\] (M\\d+) (killed \\(timeout\\)|killed|survived|stillborn) (M\\d+ .*)$");
            for (String text : Files.readAllLines(Path.of(resume))) {
                var m = line.matcher(text);
                if (!m.matches()) continue;
                var mutant = selected.stream().filter(x -> x.id().equals(m.group(1))).findFirst().orElse(null);
                if (mutant == null || !mutant.describe().split("\n")[0].equals(m.group(3)))   // originals may span lines
                    throw new IllegalStateException("resume log does not match the current mutants: " + text);
                status.put(m.group(1), m.group(2));
                if (m.group(2).startsWith("killed")) killers.putIfAbsent(m.group(1), List.of("(from resumed run)"));
            }
        }
        log("mutants: %d selected, %d resumed", selected.size(), status.size());
        var pool = Executors.newFixedThreadPool(jobs);
        for (var mutant : selected) {
            if (status.containsKey(mutant.id())) continue;
            pool.submit(() -> {
                Path dir = work.resolve("mutants").resolve(mutant.id());
                try {
                    harness.cloneProject(base, dir);
                    Path file = dir.resolve("src/main/spp").resolve(sourceRoot.relativize(mutant.file()).toString());
                    Files.writeString(file, mutant.apply(Files.readString(file)));
                    var run = byKey(harness.test(dir, work.resolve("mutants").resolve(mutant.id() + ".log")), finalKeys);
                    String state;
                    if (run.exitCode() == -1) state = "killed (timeout)";
                    else if (!run.built()) state = "stillborn";
                    else if (!run.failed().isEmpty()) { state = "killed"; killers.put(mutant.id(), run.failed()); }
                    else state = "survived";
                    status.put(mutant.id(), state);
                    log("%s %s %s", mutant.id(), state, mutant.describe());
                    if (!state.equals("stillborn")) Harness.delete(dir);
                } catch (Exception failure) {
                    status.put(mutant.id(), "error " + failure.getMessage());
                    log("%s error %s", mutant.id(), failure);
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(7, TimeUnit.DAYS);

        // 3. report
        var report = new StringBuilder();
        report.append("# spp-testgen report: ").append(demo.getFileName()).append(" / domain ").append(domain).append("\n\n");
        Map<String, Long> kinds = new LinkedHashMap<>();
        kept.forEach(t -> kinds.merge(t.kind, 1L, Long::sum));
        report.append("Generated tests passing on the current build: ").append(kept.size()).append(' ').append(kinds).append("\n\n");
        report.append("Atomic services covered: ").append(covered.size()).append(" of ").append(model.services.size()).append("\n\n");
        long scenariosCovered = kept.stream().filter(t -> t.form.equals("scenario")).map(t -> t.service).distinct().count();
        report.append("Scenarios with a functional test: ").append(scenariosCovered).append(" of ").append(model.scenarios.size()).append("\n\n");
        int killed = 0, survived = 0, stillborn = 0, killedCovered = 0, survivedCovered = 0;
        Map<String, int[]> perOperator = new java.util.TreeMap<>();
        for (var mutant : selected) {
            String state = status.getOrDefault(mutant.id(), "not run");
            boolean isCovered = covered.contains(mutant.service());
            int[] counts = perOperator.computeIfAbsent(mutant.operator(), k -> new int[3]);
            if (state.startsWith("killed")) { killed++; counts[0]++; if (isCovered) killedCovered++; }
            else if (state.equals("survived")) { survived++; counts[1]++; if (isCovered) survivedCovered++; }
            else if (state.equals("stillborn")) { stillborn++; counts[2]++; }
        }
        report.append(String.format("Mutation score (all mutants of the domain): %d killed / %d viable = %.1f%% (%d stillborn: do not compile)%n%n",
                killed, killed + survived, 100.0 * killed / Math.max(1, killed + survived), stillborn));
        report.append(String.format("Mutation score (mutants inside services with generated tests): %d / %d = %.1f%%%n%n",
                killedCovered, killedCovered + survivedCovered, 100.0 * killedCovered / Math.max(1, killedCovered + survivedCovered)));
        report.append("| operator | killed | survived | stillborn |\n|---|---|---|---|\n");
        perOperator.forEach((op, c) -> report.append("| ").append(op).append(" | ").append(c[0]).append(" | ").append(c[1]).append(" | ").append(c[2]).append(" |\n"));
        report.append("\n## Mutants\n\n");
        for (var mutant : selected) {
            String state = status.getOrDefault(mutant.id(), "not run");
            report.append("- ").append(state).append(covered.contains(mutant.service()) ? "" : " (service has no generated test)")
                  .append(": ").append(mutant.describe());
            var by = killers.get(mutant.id());
            if (by != null) report.append(" (").append(by.size()).append(" tests, e.g. `").append(by.get(0)).append("`)");
            report.append('\n');
        }
        report.append("\n## Rejection codes\n\n");
        Map<String, Set<String>> codeTests = new LinkedHashMap<>();
        for (var test : kept) for (String expectation : test.expectations)
            if (expectation.startsWith("expect rejected ")) codeTests.computeIfAbsent(expectation.substring(16, expectation.length() - 1),
                    k -> new LinkedHashSet<>()).add(test.kind);
        var codes = model.rejectionCodes();
        long covered_codes = codes.stream().filter(codeTests::containsKey).count();
        report.append(String.format("%d of %d documented codes have a generated negative test (by kind of test: %s)%n%n", covered_codes,
                codes.size(), codeTests));
        report.append("Without a generated negative test: ").append(codes.stream().filter(c -> !codeTests.containsKey(c)).toList()).append("\n");
        report.append("\n## Services not generated\n\n");
        for (var service : model.services.values()) {
            if (covered.contains(service.name())) continue;
            var reason = generator.skipped.stream().filter(s -> s.service().equals(service.name())).findFirst();
            report.append("- ").append(service.kind()).append(' ').append(service.name()).append(": ")
                    .append(reason.map(Generator.Skip::reason).orElseGet(() -> generator.tests.stream()
                            .filter(t -> t.form.equals("unit") && t.service.equals(service.name()))
                            .map(t -> disagreements.getOrDefault(t.name, unrecorded.get(t.name)))
                            .filter(java.util.Objects::nonNull).findFirst().orElse("no unit test passed")))
                    .append('\n');
        }
        var coveredScenarios = kept.stream().filter(t -> t.form.equals("scenario")).map(t -> t.service)
                .collect(java.util.stream.Collectors.toSet());
        for (var scenario : model.scenarios.keySet()) {
            if (!coveredScenarios.contains(scenario))
                report.append("- scenario ").append(scenario).append(": no functional test passed\n");
        }
        report.append("\n## Rule-derived tests the current build disagrees with (dropped, to review)\n\n");
        disagreements.forEach((name, message) -> report.append("- `").append(name).append("`: ").append(message.replace('\n', ' ')).append('\n'));
        report.append("\n## Calculations that could not be recorded\n\n");
        unrecorded.forEach((name, message) -> report.append("- `").append(name).append("`: ").append(message.replace('\n', ' ')).append('\n'));
        report.append("\nElapsed: ").append(Duration.between(began, Instant.now()).toMinutes()).append(" min, ").append(jobs).append(" parallel builds\n");
        Harness.write(work.resolve("report.md"), report.toString());
        log("report: %s", work.resolve("report.md"));
        return 0;
    }

    /** Re-keys surefire results (method test<n>_0) by the S++ test name of the n-th block. */
    private static Harness.Run byKey(Harness.Run run, List<String> keys) {
        var results = new LinkedHashMap<String, Harness.Result>();
        run.results().forEach((method, result) -> {
            var matcher = java.util.regex.Pattern.compile("test(\\d+)_\\d+").matcher(method);
            String key = matcher.matches() && Integer.parseInt(matcher.group(1)) > 0 && Integer.parseInt(matcher.group(1)) <= keys.size()
                    ? keys.get(Integer.parseInt(matcher.group(1)) - 1) : method;
            results.put(key, new Harness.Result(key, result.message()));
        });
        return new Harness.Run(run.exitCode(), results, run.log());
    }

    private static String firstLines(String message) {
        if (message == null) return "";
        var lines = message.split("\n");
        return String.join(" / ", Arrays.copyOf(lines, Math.min(3, lines.length))).trim();
    }

    private static synchronized void log(String format, Object... args) {
        System.out.println("[testgen] " + String.format(format, args));
        System.out.flush();
    }
}
