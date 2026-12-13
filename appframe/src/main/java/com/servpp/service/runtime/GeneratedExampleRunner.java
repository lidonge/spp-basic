package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.server.DefaultServiceContainer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/** Runs APP-declared scenarios; fixtures and assertions execute in generated SPP services. */
public final class GeneratedExampleRunner {
    private GeneratedExampleRunner() {}

    public static void main(String[] args) throws Exception {
        Properties examples = new Properties();
        try (var input = GeneratedExampleRunner.class.getResourceAsStream("/META-INF/spp/examples.properties")) {
            if (input == null) throw new IllegalStateException("Generated APP examples catalog is missing.");
            examples.load(input);
        }
        int count = Integer.parseInt(examples.getProperty("example.count", "0"));
        boolean child = args.length == 3 && "--spp-example-phase".equals(args[0]);
        int phase = child ? Integer.parseInt(args[2]) : -1;
        Set<String> selected = new LinkedHashSet<>(Arrays.asList(args));
        List<Integer> entries = new ArrayList<>();
        if (child) {
            int index = Integer.parseInt(args[1]);
            if (index < 0 || index >= count || phase < 0 || phase > 1
                || examples.getProperty("example." + index + ".restart.service") == null) {
                throw new IllegalArgumentException("Undeclared APP restart stage");
            }
            entries.add(index); selected.clear();
        } else {
        for (int index = 0; index < count; index++) {
            String name = examples.getProperty("example." + index + ".service");
            if (args.length == 0 || selected.remove(name)) entries.add(index);
        }
        }
        if (!selected.isEmpty()) throw new IllegalArgumentException("Undeclared APP examples: " + selected);
        if (entries.isEmpty()) throw new IllegalArgumentException("No APP examples are declared.");

        var source = new DriverManagerJdbcDataSource(
                System.getProperty("spp.runtime.jdbc.driver", "org.h2.Driver"),
                System.getProperty("spp.runtime.jdbc.url", "jdbc:h2:mem:spp_examples_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"),
                System.getProperty("spp.runtime.jdbc.username"), System.getProperty("spp.runtime.jdbc.password"));
        var mapper = new ObjectMapper().findAndRegisterModules();
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, mapper, ignored -> null);
        // The generated application constructs and wires every service (NGR); nothing is discovered from catalogs.
        var application = GeneratedApplicationDeployment.install(runtime, null);
        String configuredEvidence = System.getProperty("spp.examples.evidenceDirectory", "");
        Path evidenceDirectory = configuredEvidence.isBlank() ? null : Path.of(configuredEvidence);
        int failures = 0;
        for (int index : entries) {
            String prefix = "example." + index + ".";
            String name = examples.getProperty(prefix + "service");
            boolean restarting = !child && examples.getProperty(prefix + "restart.service") != null;
            Object request = null;
            Object result = null;
            try {
                if (restarting) {
                    ExampleProcesses.run(examples, index);
                    if (evidenceDirectory != null) { ExampleEvidenceWriter.write(evidenceDirectory, name + "__restart", null,
                            java.util.Map.of("completedStages", 2), null); }
                    System.out.println("PASS " + name);
                    continue;
                }
                String stagePrefix = child && phase == 1 ? prefix + "restart." : prefix;
                name = examples.getProperty(stagePrefix + "service");
                Service service = DefaultServiceContainer.getInstance().getService(name);
                if (service == null) throw new IllegalStateException("Generated service is missing: " + name);
                // Example tooling: the empty request of the declared stage, built from its generated type (as JSON input would be).
                request = mapper.convertValue(java.util.Map.of(), application.requestType(name));
                String participants = examples.getProperty(stagePrefix + "participants", "");
                for (String participant : participants.split(",")) {
                    if (!participant.isBlank()) initializeProperty(request, participant);
                }
                if (service instanceof ScopeMetadataProvider metadata && metadata.getInputHeaderName() != null) {
                    Object header = initializeProperty(request, "appHeader");
                    if (metadata.hasIdempotencyKeyField()) {
                        var headerModel = (com.servpp.service.ngr.SppModel) header;
                        headerModel.sppSet(property(headerModel, metadata.getIdempotencyKeyFieldName()), name + ":" + UUID.randomUUID());
                    }
                }
                try (var fault = ExampleServiceFaults.activate(examples.getProperty(prefix + "fault.service"),
                        examples.getProperty(prefix + "fault.timing"),
                        Integer.parseInt(examples.getProperty(prefix + "fault.times", "1")),
                        examples.getProperty(prefix + "fault.afterService"));
                        var barrier = ExampleServiceBarrier.activate(examples.getProperty(prefix + "barrier.service"),
                            Integer.parseInt(examples.getProperty(prefix + "barrier.parties", "0")));
                        var jdbcFault = ExampleJdbcFaults.activate(examples.getProperty(prefix + "jdbcFault.service"),
                            examples.getProperty(prefix + "jdbcFault.point"))) {
                    result = service.execute(request);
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

    private static Object initializeProperty(Object owner, String name) {
        var model = (com.servpp.service.ngr.SppModel) owner;
        String property = property(model, name);
        Object value = model.sppNewFact(property);
        if (value == null) throw new IllegalStateException("EXAMPLE_PARTICIPANT_NOT_A_MODEL: " + owner.getClass().getName() + "." + name);
        model.sppSet(property, value);
        return value;
    }

    /** The declared property a setter-style name denotes (first letter case-insensitive, as set + Name was). */
    private static String property(com.servpp.service.ngr.SppModel model, String name) {
        for (String property : model.sppProperties())
            if (property.equals(name)) return property;
        for (String property : model.sppProperties())
            if (property.length() == name.length() && Character.toUpperCase(property.charAt(0)) == Character.toUpperCase(name.charAt(0))
                    && property.substring(1).equals(name.substring(1))) return property;
        throw new IllegalStateException("EXAMPLE_PROPERTY_UNKNOWN: " + model.getClass().getName() + "." + name);
    }
}
