package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Runs APP-declared scenarios; fixtures and assertions execute in generated SPP services. */
public final class GeneratedExampleRunner {
    private GeneratedExampleRunner() {}

    public static void main(String[] args) throws Exception {
        for (String property : System.getProperties().stringPropertyNames()) {
            if (property.startsWith("spp.runtime.jdbc."))
                throw new IllegalArgumentException("The APP example runner uses its generated test database. Remove the legacy -D"
                        + property + " option.");
        }
        var applications = GeneratedApplications.load();
        String deployment = applications.applicationOf(null);
        var examples = applications.examples(deployment);
        var cases = examples.entries();
        int count = cases.size();
        boolean child = args.length == 3 && "--spp-example-phase".equals(args[0]);
        int phase = child ? Integer.parseInt(args[2]) : -1;
        Set<String> selected = new LinkedHashSet<>(Arrays.asList(args));
        List<Integer> entries = new ArrayList<>();
        if (child) {
            int index = Integer.parseInt(args[1]);
            if (index < 0 || index >= count || phase < 0 || phase > 1
                || cases.get(index).restart() == null) {
                throw new IllegalArgumentException("Undeclared APP restart stage");
            }
            entries.add(index); selected.clear();
        } else {
            for (int index = 0; index < count; index++) {
                String name = cases.get(index).start().name();
                if (args.length == 0 || selected.remove(name)) entries.add(index);
            }
        }
        if (!selected.isEmpty()) throw new IllegalArgumentException("Undeclared APP examples: " + selected);
        if (entries.isEmpty()) throw new IllegalArgumentException("No APP examples are declared.");

        GeneratedApplication application = null;
        String configuredEvidence = System.getProperty("spp.examples.evidenceDirectory", "");
        Path evidenceDirectory = configuredEvidence.isBlank() ? null : Path.of(configuredEvidence);
        int failures = 0;
        for (int index : entries) {
            var example = cases.get(index);
            var stage = phase == 1 ? example.restart().resume() : example.start();
            String name = stage.name();
            boolean restarting = !child && example.restart() != null;
            Object request = null;
            Object result = null;
            try {
                if (restarting) {
                    ExampleProcesses.run(example, index);
                    if (evidenceDirectory != null) { ExampleEvidenceWriter.write(evidenceDirectory, name + "__restart", null,
                            java.util.Map.of("completedStages", 2), null); }
                    System.out.println("PASS " + name);
                    continue;
                }
                if (application == null) {
                    var source = child ? example.restart().database() : examples.database();
                    var host = LocalResources.forLocalTests(source.get(), new ObjectMapper().findAndRegisterModules()
                            .registerModule(SppDateTimeJson.outputModule()));
                    application = applications.bootLocal(deployment, host);
                    host.install(application);
                }
                Service service = application.services().get(name);
                if (service == null) throw new IllegalStateException("Generated service is missing: " + name);
                request = stage.request().get();
                try (var fault = ExampleServiceFaults.activate(example.faultService(), example.timing(),
                            example.times(), example.afterService());
                        var barrier = ExampleServiceBarrier.activate(example.barrierService(), example.parties());
                        var jdbcFault = ExampleJdbcFaults.activate(example.jdbcService(), example.point())) {
                    result = HttpRouteServer.enter(service, request);
                    fault.verifyTriggered();
                    barrier.verifyReached();
                    jdbcFault.verifyTriggered();
                }
                if (evidenceDirectory != null) { ExampleEvidenceWriter.write(evidenceDirectory, name, request, result, null); }
                System.out.println("PASS " + name);
            } catch (Exception | Error failure) {
                failures++;
                if (evidenceDirectory != null) {
                    try { ExampleEvidenceWriter.write(evidenceDirectory, restarting ? name + "__restart" : name, request, result, failure); }
                    catch (Exception exportFailure) { if (exportFailure != failure) { failure.addSuppressed(exportFailure); } }
                }
                System.err.println("FAIL " + name + ": " + failure);
                failure.printStackTrace(System.err);
            }
        }
        System.out.println("APP examples: " + (entries.size() - failures) + " passed, " + failures + " failed");
        if (failures != 0) throw new IllegalStateException("APP examples failed: " + failures);
    }
}
