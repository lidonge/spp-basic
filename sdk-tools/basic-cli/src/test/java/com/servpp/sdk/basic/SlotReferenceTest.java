package com.servpp.sdk.basic;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.servpp.lang.test.SppTestCompiler;
import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashMap;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@code p.f = v}, where {@code f} is a singular participant fact, points {@code p.f} at {@code v} on every target: the
 * object the fact referred to before is left as it was, a later write through {@code p.f} changes {@code v}, a
 * constructor, a {@code .copy} or a take gives a new object, and a right side that finds nothing leaves the fact
 * empty (fixture {@code slot-reference}). Native always; Spring when spp.spring.verifyGeneratedProjects is set; ts-nest
 * when SPP_TS_TEST_DATABASE_URL names a PostgreSQL database (generated in any case). The native optimistic retry puts
 * every slot back to the object it referred to before the attempt (fixture {@code slot-reference-retry}).
 */
public class SlotReferenceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private Path build(String fixture, String target) throws Exception {
        var output = temporary.getRoot().toPath().resolve(fixture + "-" + target);
        Main.run(new String[]{"build", "--target", target, "--source", fixture(fixture).toString(),
                "--tests", fixture(fixture).toString(), "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private static String sources(Path root) throws Exception {
        try (var files = Files.walk(root)) {
            var code = new StringBuilder();
            for (var file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList())
                code.append(Files.readString(file));
            return code.toString();
        }
    }

    @Test public void nativeSlotAssignmentIsAReference() throws Throwable {
        var input = fixture("slot-reference");
        var failures = nativeFailures(input, input.resolve("board.spptest"), 11);
        assertTrue(String.join("\n", failures.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList()),
                failures.isEmpty());
    }

    @Test public void nativeSlotAssignmentEmitsNoMerge() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-native");
        Main.run(new String[]{"generate", "--source", fixture("slot-reference").toString(), "--output", output.toString(),
                "--environment", "testing"});
        String code = sources(output.resolve("src/main/java"));
        assertFalse(code, code.contains("ParticipantFacts.assign("));
        assertFalse(code, code.contains(".projectInto("));
    }

    @Test public void springSlotAssignmentIsAReference() throws Exception {
        var output = build("slot-reference", "spring-mybatis");
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(output);
        String rules = Files.readString(output.resolve("src/main/java/com/servpp/generated/pf/BoardRules.java"));
        assertFalse(rules, rules.contains("SppParticipants.assign("));
    }

    @Test public void tsSlotAssignmentIsAReference() throws Exception {
        TakeValueCopyTest.runTs(build("slot-reference", "ts-nest"));
    }

    /**
     * T11: slot references may form a cycle while the scenario runs; the reply cuts it where
     * it closes: written depth first, a fact whose value is an object already on the path is left out (a self
     * reference, two facts referring to each other, an element referring back to the owner of its collection). A fact
     * into the cycle from outside writes the cycle below it in full up to where it closes. A cycle broken before the
     * reply, and an object referred to twice without a cycle, are written as before. T13: a {@code .copy} of facts that refer to each other keeps the cycle and leaves the original
     * unchanged; a copy of facts that share one object shares one copy of it (Spring and ts-nest run the same through
     * {@code slot-reference-cycle-web}).
     */
    @Test public void nativeReplyCutsAReferenceCycle() throws Throwable {
        var input = fixture("slot-reference-cycle");
        var failures = nativeFailures(input, input.resolve("ring.spptest"), 10);
        assertTrue(String.join("\n", failures.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList()),
                failures.isEmpty());
    }

    /** T11 on Spring: the reply cuts the cycle where it closes, the same JSON as on native and ts-nest. */
    @Test public void springReplyCutsAReferenceCycle() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture("slot-reference-cycle").toString(),
                "--tests", fixture("slot-reference-cycle-web").toString(), "--environment", "testing", "--out", output.toString()});
        assertTrue(Files.exists(output.resolve("src/main/java/com/servpp/generated/SppReferenceCycles.java")));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/ring/RingCycleSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(fixture("slot-reference-cycle-web").resolve("RingCycleSpringTest.java.txt"), test);
            Files.copy(fixture("slot-reference-cycle-web").resolve("CutShapesSpringTest.java.txt"),
                    test.resolveSibling("CutShapesSpringTest.java"));
            SpringTargetTest.verify(output);
        }
    }

    /** T11 on ts-nest: the reply cuts the cycle where it closes, the same JSON as on native and Spring. */
    @Test public void tsReplyCutsAReferenceCycle() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", fixture("slot-reference-cycle").toString(),
                "--tests", fixture("slot-reference-cycle-web").toString(), "--environment", "testing", "--out", output.toString()});
        Files.copy(fixture("slot-reference-cycle-web").resolve("ring-cycle.test.ts.txt"), output.resolve("test/ring-cycle.test.ts"));
        TakeValueCopyTest.runTs(output);
    }

    /**
     * Which models can hold a reference cycle is decided by the compiler from the declared types, never by
     * reflection at run time. Native: a model that can reach a type-level cycle (on one, or holding one, as a request
     * does) is marked {@code SppModel.ReachesCycle}; a reply or trace writer cuts cycles only in marked classes and
     * storage walks only them. Spring: such a model implements {@code SppReferenceCycles.Checked} (its generated walk is
     * the storage refusal) and the reply cut is a serializer change for those classes only (a resource reply record that
     * lists such a participant's facts names the participant it stands for); no controller or advice runs per reply. A project without a type-level cycle has neither.
     */
    @Test public void cycleChecksAreGeneratedOnlyWhereACycleCanBeReached() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-native-models");
        Main.run(new String[]{"generate", "--source", fixture("slot-reference-cycle").toString(), "--output", output.toString(),
                "--environment", "testing"});
        var models = output.resolve("src/main/java/com/servpp/generated/ring/model");
        for (String reaches : List.of("Node", "Pair", "Book", "Line", "T11aRequest", "T11cRequest"))
            assertTrue(reaches, Files.readString(models.resolve(reaches + ".java")).contains("SppModel.ReachesCycle"));
        for (String acyclic : List.of("Leaf", "Box", "T13cRequest"))
            assertFalse(acyclic, Files.readString(models.resolve(acyclic + ".java")).contains("ReachesCycle"));
        var plain = temporary.getRoot().toPath().resolve("slot-reference-native-models");
        Main.run(new String[]{"generate", "--source", fixture("slot-reference").toString(), "--output", plain.toString(),
                "--environment", "testing"});
        assertFalse(sources(plain.resolve("src/main/java")).contains("ReachesCycle"));

        var spring = build("slot-reference-cycle", "spring-mybatis").resolve("src/main/java/com/servpp/generated");
        String helper = Files.readString(spring.resolve("SppReferenceCycles.java"));
        assertFalse(helper, helper.contains("java.lang.reflect") || helper.contains("ResponseBodyAdvice"));
        assertTrue(helper, helper.contains("BeanSerializerModifier"));
        for (String reaches : List.of("Node", "Pair", "Book", "Line"))
            assertTrue(reaches, Files.readString(spring.resolve("ring/" + reaches + ".java")).contains("SppReferenceCycles.Checked"));
        for (String acyclic : List.of("Leaf", "Box"))
            assertFalse(acyclic, Files.readString(spring.resolve("ring/" + acyclic + ".java")).contains("SppReferenceCycles"));
        for (String scenario : List.of("T11a", "T11c", "T13d")) {
            String controller = Files.readString(spring.resolve("ring/" + scenario + "Controller.java"));
            assertFalse(scenario, controller.contains("requireAcyclic"));
            assertTrue(scenario, controller.contains("implements SppReferenceCycles.StandsFor"));
        }
        assertFalse(Files.readString(spring.resolve("ring/T13cController.java")).contains("SppReferenceCycles"));
    }

    /** No model on a reference cycle: no cut and no storage check is generated (Spring, ts-nest). */
    @Test public void withoutReferenceCyclesNothingIsGenerated() throws Exception {
        var output = build("slot-reference", "spring-mybatis");
        assertFalse(Files.exists(output.resolve("src/main/java/com/servpp/generated/SppReferenceCycles.java")));
        var ts = build("slot-reference", "ts-nest");
        assertFalse(Files.exists(ts.resolve("src/cycles.ts")));
    }

    /**
     * A cycle formed after the transaction committed is cut in the reply; the committed row stays. Storing: a
     * participant whose stored facts refer back to it is refused inside the transaction with PARTICIPANT_REFERENCE_CYCLE
     * and nothing is stored; the same participant without the cycle is stored (fixture
     * {@code slot-reference-cycle-store}).
     */
    @Test public void nativeStoredOrRepliedCycleIsRefused() throws Throwable {
        var input = fixture("slot-reference-cycle-store");
        var failures = nativeFailures(input, input.resolve("loop.spptest"), 2);
        assertTrue(String.join("\n", failures.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList()),
                failures.isEmpty());
    }

    /**
     * A technical service that reads the facts of an intercepted calculation which left them referring to each other
     * sees them with the cycle cut where it closes, as a reply or trace does; the transaction commits. Native only:
     * ts-nest does not run custom interception yet.
     */
    @Test public void nativeInterceptedCycleIsCut() throws Throwable {
        var input = fixture("slot-reference-cycle-intercept");
        var failures = nativeFailures(input, input.resolve("watch.spptest"), 1);
        assertTrue(String.join("\n", failures.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList()),
                failures.isEmpty());
    }

    /**
     * On Spring: cut in the reply after commit, the committed row stays; a stored participant with a cycle is
     * refused inside the transaction with PARTICIPANT_REFERENCE_CYCLE and nothing is stored.
     */
    @Test public void springStoredOrRepliedCycle() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-store-spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture("slot-reference-cycle-store").toString(),
                "--tests", fixture("slot-reference-cycle-store-web").toString(), "--environment", "testing", "--out", output.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/loop/LoopCycleSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(fixture("slot-reference-cycle-store-web").resolve("LoopCycleSpringTest.java.txt"), test);
            SpringTargetTest.verify(output);
        }
    }

    /**
     * A coordinated request on Spring: the reply cut after commit is the request's outcome and is replayed. A reply
     * that fails to serialize once is recovered without repeating the write
     * (fixture {@code slot-reference-cycle-request}).
     */
    @Test public void springCoordinatedRequestKeepsItsOutcome() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-request-spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture("slot-reference-cycle-request").toString(),
                "--environment", "testing", "--out", output.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/req/RequestCycleSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(fixture("slot-reference-cycle-request-web").resolve("RequestCycleSpringTest.java.txt"), test);
            SpringTargetTest.verify(output);
        }
    }

    @Test public void nativeCoordinatedReplyCutsMemberBackReference() throws Exception {
        NativeHttpApp.run(temporary, fixture("slot-reference-cycle-replay"), "books.spptest",
                "com.servpp.generated.BooksAppApplication", (client, port, generated) -> {
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            String book = "{\"code\":\"b\",\"lines\":[{\"code\":\"l\"}]}";
            for (String name : List.of("markLinked", "markAfterLink")) {
                String body = "{\"mark\":{\"code\":\"" + name + "\"},\"book\":" + book + "}";
                var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/api/books." + name))
                        .header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build();
                var reply = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
                assertEquals(reply.body(), 200, reply.statusCode());
                assertEquals(json.readTree(book), json.readTree(reply.body()).at("/participants/book"));
            }
        });
    }

    @Test public void springCoordinatedReplyCutsMemberBackReference() throws Exception {
        var output = build("slot-reference-cycle-replay", "spring-mybatis");
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/books/BookReplaySpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(fixture("slot-reference-cycle-replay").resolve("BookReplaySpringTest.java.txt"), test);
            SpringTargetTest.verify(output);
        }
    }

    @Test public void tsCoordinatedReplyCutsMemberBackReference() throws Exception {
        var output = build("slot-reference-cycle-replay", "ts-nest");
        Files.copy(fixture("slot-reference-cycle-replay").resolve("book-replay.test.ts.txt"),
                output.resolve("test/book-replay.test.ts"));
        TakeValueCopyTest.runTs(output);
        if (System.getenv("SPP_TS_TEST_DATABASE_URL") != null)
            System.out.println("Coordinated reply and replay verified on PostgreSQL");
    }

    /**
     * On ts-nest: cut in the reply after commit with the committed row kept; the stored cycle is refused
     * with PARTICIPANT_REFERENCE_CYCLE and not stored.
     */
    @Test public void tsStoredOrRepliedCycle() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-store-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", fixture("slot-reference-cycle-store").toString(),
                "--tests", fixture("slot-reference-cycle-store-web").toString(), "--environment", "testing", "--out", output.toString()});
        Files.copy(fixture("slot-reference-cycle-store-web").resolve("loop-cycle.test.ts.txt"), output.resolve("test/loop-cycle.test.ts"));
        TakeValueCopyTest.runTs(output);
    }

    /**
     * The native HTTP routes write a reply whose participants refer to each other with the cycle cut where it closes
     * (b written inside a without its fact back to a): the envelope route with and without a reply presenter (the
     * presenter reads the cut facts), and the APP operation routes, one projecting a participant, one a rendered text
     * (fixture {@code slot-reference-cycle-http}).
     */
    @Test public void nativeHttpRoutesCutACycle() throws Exception {
        String a = "{\"code\":\"a\",\"peer\":{\"code\":\"b\"}}", b = "{\"code\":\"b\",\"peer\":{\"code\":\"a\"}}";
        String[][] routes = {{"/api/hop.plain", "{\"pair\":{}}", "/participants/pair/a", a},
                {"/api/hop.plain", "{\"pair\":{}}", "/participants/pair/b", b},
                {"/api/hop.shown", "{\"pair\":{}}", "/participants/pair/a", a},
                {"/api/hop.shown", "{\"pair\":{}}", "/participants/pair/text", "\"Linked ab.\""},
                {"/hop/pairs/link", "{\"order\":\"o\"}", "", "{\"order\":\"ab\",\"first\":" + a + "}"},
                {"/hop/pairs/show", "{\"order\":\"o\"}", "", "{\"text\":\"Linked ab.\"}"}};
        var failures = nativeRoutes("slot-reference-cycle-http", "HopAppApplication", routes);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    private static final String PAIR = "{\"pair\":{\"a\":{\"code\":\"a\"},\"b\":{\"code\":\"b\"},\"c\":{\"code\":\"c\"}}}";
    private static final String BOOK = "{\"book\":{\"code\":\"k\",\"lines\":[{\"code\":\"l1\"},{\"code\":\"l2\"}]}}";
    private static final String FOREST = "{\"forest\":{\"root\":{\"code\":\"r\"},\"all\":[{\"code\":\"x\"},{\"code\":\"y\"}]}}";
    private static final String CROWD = "{\"crowd\":{\"code\":\"c\"}}";
    private static final String LONER = "{\"loner\":{\"code\":\"c\"}}";
    /**
     * Scenario, request, JSON pointer below the participants, the reply written there: the same table is in the Spring
     * ({@code RingCycleSpringTest}) and ts-nest ({@code ring-cycle.test.ts}) tests, so the three targets write the same
     * JSON for the same model.
     */
    private static final String[][] RING_REPLIES = {
        {"t11a", PAIR, "/pair/a", "{\"code\":\"a\",\"other\":null}"},
        {"t11b", PAIR, "/pair/a", "{\"code\":\"a\",\"peer\":{\"code\":\"b\",\"other\":null},\"other\":null}"},
        {"t11b", PAIR, "/pair/b", "{\"code\":\"b\",\"peer\":{\"code\":\"a\",\"other\":null},\"other\":null}"},
        {"t11c", BOOK, "/book/lines", "[{\"code\":\"l1\"},{\"code\":\"l2\"}]"},
        {"t11e", PAIR, "/pair/a/peer", "{\"code\":\"c\",\"peer\":null,\"other\":null}"},
        {"t11e", PAIR, "/pair/b/peer", "{\"code\":\"c\",\"peer\":null,\"other\":null}"},
        {"t11f", PAIR, "/pair/c", "{\"code\":\"c\",\"peer\":{\"code\":\"b\",\"peer\":{\"code\":\"a\",\"other\":null},\"other\":null},\"other\":null}"},
        // Element rule: an element that is an object on the current path is left out of its collection.
        {"t14a", FOREST, "/forest/root", "{\"code\":\"r\",\"kids\":[]}"},
        {"t14b", FOREST, "/forest/root", "{\"code\":\"r\",\"kids\":[{\"code\":\"x\",\"kids\":[]},{\"code\":\"y\",\"kids\":[]}]}"},
        {"t14b", FOREST, "/forest/all", "[{\"code\":\"x\",\"kids\":[{\"code\":\"r\",\"kids\":[{\"code\":\"y\",\"kids\":[]}]}]},"
                + "{\"code\":\"y\",\"kids\":[{\"code\":\"r\",\"kids\":[{\"code\":\"x\",\"kids\":[]}]}]}]"},
        // A participant whose own fact is the participant itself.
        {"t16a", LONER, "/loner", "{\"code\":\"c\"}"},
        // the participant's own collection holds the participant: left out of it, as is its fact that is itself
        {"t17a", CROWD, "/crowd", "{\"code\":\"c\",\"peers\":[{\"code\":\"o\",\"peer\":null,\"peers\":[]}]}"},
    };

    /**
     * APP operation routes that project facts of a participant (path, request body, JSON pointer, expected JSON): a
     * fact is cut against its participant and the objects above it, as in the whole reply. Shared with the Spring and
     * ts-nest tests like {@link #RING_REPLIES}.
     */
    private static final String[][] APP_REPLIES = {
        {"/ring/pairs/links", "{\"order\":\"o\"}", "", "{\"a\":{\"code\":\"a\",\"peer\":{\"code\":\"b\",\"other\":null},\"other\":null}}"},
        {"/ring/crowds/peer", "{\"code\":\"c\"}", "", "{}"},
        {"/ring/crowds/peers", "{\"code\":\"c\"}", "", "{\"peers\":[{\"code\":\"o\",\"peer\":null,\"peers\":[]}]}"},
        {"/ring/books/lines", "{\"code\":\"k\"}", "", "{\"lines\":[{\"code\":\"l1\"},{\"code\":\"l2\"}]}"},
    };

    /**
     * A participant fact declared {@code Cell[][]} is accepted by semantic analysis (the grammar allows repeated
     * dimensions) and is generated as one list of the element type, so a participant fact is never a list of lists and
     * the element rule of the cut needs no second level for facts (the nested rule is covered by CycleCutTest). The
     * model still reaches a cycle and is marked.
     */
    @Test public void aTwoDimensionalParticipantFactIsOneListOnNative() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-grid-native");
        Main.run(new String[]{"generate", "--source", fixture("slot-reference-cycle-grid").toString(), "--output", output.toString(),
                "--environment", "testing"});
        String cell = Files.readString(output.resolve("src/main/java/com/servpp/generated/grid/model/Cell.java"));
        assertTrue(cell, cell.contains("List<@Valid Cell> rows"));
        assertFalse(cell, cell.contains("List<List<"));
        assertTrue(cell, cell.contains("SppModel.ReachesCycle"));
    }

    /**
     * An APP route that projects a fact two levels below its participant ({@code peer=pair.a.peer}, fixture
     * {@code slot-reference-cycle-nested}): the participant and the owner of the fact are on the output path while it is
     * written. A fact that is its own owner has no key; one that refers back to its owner is written without it.
     * ts-nest does not compile nested payload paths, so this is native and Spring only.
     */
    private static final String[][] NESTED_REPLIES = {
        {"/nest/pairs/self", "{\"order\":\"o\"}", "", "{}"},
        {"/nest/pairs/two", "{\"order\":\"o\"}", "", "{\"peer\":{\"code\":\"b\"}}"},
    };

    @Test public void nativeNestedFactIsCutAgainstTheObjectsAboveIt() throws Exception {
        var failures = nativeRoutes("slot-reference-cycle-nested", "NestAppApplication", NESTED_REPLIES);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    @Test public void springNestedFactIsCutAgainstTheObjectsAboveIt() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-cycle-nested-spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture("slot-reference-cycle-nested").toString(),
                "--tests", fixture("slot-reference-cycle-nested-web").toString(), "--environment", "testing", "--out", output.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/nest/NestCycleSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(fixture("slot-reference-cycle-nested-web").resolve("NestCycleSpringTest.java.txt"), test);
            SpringTargetTest.verify(output);
        }
    }

    /** The APP routes of {@link #APP_REPLIES} on the native wire. */
    @Test public void nativeAppRoutesCutAgainstTheirParticipant() throws Exception {
        var failures = nativeRoutes("slot-reference-cycle", "RingAppApplication", APP_REPLIES);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /** T11 on the native wire: the cut replies of {@link #RING_REPLIES}, byte for byte as on Spring and ts-nest. */
    @Test public void nativeReplyCutsTheCycleAsTheOtherTargets() throws Exception {
        var routes = new ArrayList<String[]>();
        for (String[] reply : RING_REPLIES)
            routes.add(new String[]{"/api/ring." + reply[0], reply[1], "/participants" + reply[2], reply[3]});
        var failures = nativeRoutes("slot-reference-cycle", "RingAppApplication", routes.toArray(String[][]::new));
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /**
     * Generates and serves a native project and posts each route (path, request body, JSON pointer, expected JSON at
     * the pointer); a route that does not answer 200 with that JSON is a failure.
     */
    private List<String> nativeRoutes(String fixture, String application, String[][] routes) throws Exception {
        var output = temporary.getRoot().toPath().resolve(fixture + "-http-native");
        Main.run(new String[]{"generate", "--source", fixture(fixture).toString(), "--output", output.toString(),
                "--environment", "testing"});
        Path classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        // The generated classes over this test's own class path: the server's pool threads load the same runtime.
        var urls = List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        var failures = new ArrayList<String>();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), SlotReferenceTest.class.getClassLoader())) {
            thread.setContextClassLoader(loader);
            var type = loader.loadClass("com.servpp.generated." + application);
            try (var app = (AutoCloseable) type.getConstructor().newInstance();
                 var server = (AutoCloseable) type.getMethod("serve", java.net.InetSocketAddress.class)
                         .invoke(app, new java.net.InetSocketAddress("127.0.0.1", 0));
                 var client = java.net.http.HttpClient.newHttpClient()) {
                int port = (int) server.getClass().getMethod("port").invoke(server);
                var json = new com.fasterxml.jackson.databind.ObjectMapper();
                for (String[] route : routes) {
                    java.net.http.HttpResponse<String> reply;
                    try {
                        reply = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + route[0]))
                                        .timeout(java.time.Duration.ofSeconds(20)).header("Content-Type", "application/json")
                                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(route[1])).build(),
                                java.net.http.HttpResponse.BodyHandlers.ofString());
                    } catch (java.io.IOException noReply) {
                        failures.add(route[0] + ": no reply (" + noReply + ")");
                        continue;
                    }
                    var seen = reply.body().startsWith("{") ? json.readTree(reply.body()).at(route[2]) : null;
                    if (reply.statusCode() != 200 || !json.readTree(route[3]).equals(seen))
                        failures.add(route[0] + " " + route[2] + ": " + reply.statusCode() + " " + reply.body());
                }
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
        return failures;
    }

    /**
     * T8: a calculate before the transaction, in the replayed step, moves the slot to another scenario participant or
     * to a stored member; every attempt is rejected by the transfer's bound, so the step is replayed and then returned.
     * Each replay first puts the slot back to the caller's object and leaves the object it pointed at unchanged.
     */
    @Test(timeout = 300_000) public void nativeRetryRestoresSlotPointers() throws Exception {
        var loader = retryProject();
        var failures = new ArrayList<String>();
        try (loader) {
            for (String scenario : List.of("spendMember", "spendTag", "spendBadge", "spendInside")) {
                var rejected = retry(loader, scenario, 5, 10);
                expect(failures, "T8 rejected " + scenario, rejected, Map.of("open", "accepted", "tag m2", "accepted",
                        "outcome", "rejected QUANTUM_BOUND_REJECTED", "heldIsOriginal", true, "originalCode", "a",
                        "tagCode", "b", "badgeIsOriginal", true, "originalBadgeCode", "c", "badgeCode", "d"));
            }
            // Every replay starts with the caller's object back in the slot, unconfirmed; the wallet read in the
            // step stays confirmed; a stored member is confirmed through its owner, not by itself, wherever a slot points.
            var member = retry(loader, "spendMember", 5, 10);
            expectConfirmations(failures, "T8 spendMember", member, "before pickMember", 2, "held=false", "wallet=true", "member=false");
            expectConfirmations(failures, "T8 spendMember", member, "after pickMember", 2, "held=false", "wallet=true", "member=false");
            expect(failures, "T8 accepted spendMember", retry(loader, "spendMember", 50, 10),
                    Map.of("outcome", "accepted", "heldCode", "m2", "originalCode", "a"));
            expect(failures, "T8 accepted spendTag", retry(loader, "spendTag", 50, 10),
                    Map.of("outcome", "accepted", "heldIsTag", true, "originalCode", "a"));
            expect(failures, "T8 accepted spendBadge", retry(loader, "spendBadge", 50, 10),
                    Map.of("outcome", "accepted", "badgeIsParticipant", true, "originalBadgeCode", "c"));
            // T7: the quantum update's reference to the first badge survives the calculate that moves the slot on.
            expect(failures, "T7 grabThenRegrab", retry(loader, "grabThenRegrab", 50, 10),
                    Map.of("outcome", "accepted", "badges", List.of("x1", "x2"), "badgeIsLast", true));
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /**
     * T12: the replayed step restores slots that refer to each other. (a) The cycle was formed in an earlier step; the
     * replayed step moves a slot and is bounded every time: both badges still refer to each other, the moved slot is
     * back. (c) The same step accepted: the rows committed by both steps. (b) The replayed step forms the cycle itself
     * and is bounded: both slots are back to empty. T14: the cycle formed inside a transaction that fails is undone
     * before its fail block runs.
     */
    @Test(timeout = 300_000) public void nativeRetryRestoresSlotsThatReferToEachOther() throws Exception {
        var loader = retryProject();
        var failures = new ArrayList<String>();
        try (loader) {
            expect(failures, "T12a", retry(loader, "spendPaired", 5, 10), Map.of(
                    "outcome", "rejected QUANTUM_BOUND_REJECTED", "heldPeerIsBadge", true, "badgePeerIsHeld", true,
                    "badgeIsOriginal", true, "originalBadgeCode", "c", "badgeCode", "d"));
            var paired = retry(loader, "spendPaired", 5, 10);
            expectConfirmations(failures, "T12a", paired, "before pickBadge", 2, "badge=false");
            expectConfirmations(failures, "T12a", paired, "after pickBadge", 2, "badge=false");
            expect(failures, "T12c", retry(loader, "spendPaired", 50, 10), Map.of(
                    "outcome", "accepted", "heldPeerIsBadge", true, "badgePeerIsHeld", true, "badgeIsParticipant", true,
                    "walletCash", List.of("40"), "sinkCash", List.of("10")));
            expect(failures, "T12b", retry(loader, "pairInside", 5, 10), Map.of(
                    "outcome", "rejected QUANTUM_BOUND_REJECTED", "heldPeerEmpty", true, "badgePeerEmpty", true));
            expect(failures, "T14", retry(loader, "pairThenFail", 5, 10), Map.of(
                    "heldPeerEmpty", true, "badgePeerEmpty", true, "amount", 0L));
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /**
     * (a) The replayed step's update fails its version check once: a technical service adds one to the stored
     * version from a second connection before the first attempt's update. The replay re-reads the row, the slot moved
     * by the calculate in the step is put back first and moved again, and the second attempt commits (version 0, +1
     * from the second connection, +1 by the update). (b) T5b with a stored member: the slot moves to a member of the
     * confirmed wallet, then to nothing; the wallet stays confirmed and the slot carries no confirmation of its own.
     */
    @Test(timeout = 300_000) public void nativeRetryAfterAVersionConflictAndConfirmations() throws Exception {
        var loader = retryProject();
        var failures = new ArrayList<String>();
        try (loader) {
            var conflict = retry(loader, "spendConflict", 50, 10);
            expect(failures, "version conflict", conflict, Map.of("outcome", "accepted", "bumps", 2,
                    "sinkRow", Map.of("note", "d", "spp_version", "2"), "badgeIsParticipant", true, "originalBadgeCode", "c", "badgeCode", "d"));
            expectConfirmations(failures, "version conflict", conflict, "before pickBadge", 2, "badge=false");
            var empty = retry(loader, "emptyAfterMember", 50, 10);
            expect(failures, "T5b member", empty, Map.of("outcome", "accepted", "walletTags", List.of("m1", "m2")));
            expectConfirmations(failures, "T5b member", empty, "after pickMember", 1, "held=false", "wallet=true", "member=false");
            expectConfirmations(failures, "T5b member", empty, "after dropHeld", 1, "held=false", "wallet=true", "member=false");
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static void expectConfirmations(List<String> failures, String name, Map<String, Object> outcome, String call,
                                            int atLeast, String... states) {
        var seen = (List<String>) outcome.get("confirmations");
        var calls = seen == null ? List.<String>of() : seen.stream().filter(line -> line.startsWith(call + " ")).toList();
        if (calls.size() < atLeast) {
            failures.add(name + ": expected at least " + atLeast + " '" + call + "' but saw " + seen + " in " + outcome);
            return;
        }
        for (String line : calls)
            for (String state : states)
                if (!(" " + line + " ").contains(" " + state + " ")) {
                    failures.add(name + ": " + call + " expected " + state + " but saw " + line + " in " + seen);
                    return;
                }
    }

    private static void expect(List<String> failures, String name, Map<String, Object> outcome, Map<String, Object> expected) {
        for (var entry : expected.entrySet())
            if (!entry.getValue().equals(outcome.get(entry.getKey()))) {
                failures.add(name + ": " + entry.getKey() + " expected " + entry.getValue() + " but was "
                        + outcome.get(entry.getKey()) + " in " + outcome);
                return;
            }
    }

    private Path database;

    @SuppressWarnings("unchecked")
    private Map<String, Object> retry(URLClassLoader loader, String scenario, long cash, long amount) throws Exception {
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            String url = "jdbc:h2:file:" + database.resolve("phy") + ";LOCK_TIMEOUT=20000";
            return (Map<String, Object>) loader.loadClass("slotretry.Driver")
                    .getMethod("run", String.class, String.class, long.class, long.class)
                    .invoke(null, url, scenario, cash, amount);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private URLClassLoader retryProject() throws Exception {
        Path source = temporary.newFolder("retry-source").toPath();
        var fixtures = fixture("slot-reference-retry");
        Files.copy(fixtures.resolve("purse.spp"), source.resolve("purse.spp"));
        Files.copy(fixtures.resolve("purse.app"), source.resolve("purse.app"));
        database = temporary.newFolder("retry-db").toPath();
        String url = "jdbc:h2:file:" + database.resolve("phy") + ";LOCK_TIMEOUT=20000";
        Files.writeString(source.resolve("purse.phy"), """
                domain purse;
                phy { environment testing {
                    technical service bumper { implementation: "slotretry.Bumper"; }
                    technical service confirmations { implementation: "slotretry.Confirmations"; }
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend purseDb { adapter localJdbc; at purseResource; repository records; quantumStore q;
                        config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver"; }
                    quantumStore q { adapter jdbcQuantum; config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "journal"; config valueTable = "vals"; }
                } }
                """.formatted(url));
        var output = temporary.getRoot().toPath().resolve("retry-generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var drivers = temporary.newFolder("retry-driver").toPath();
        var classes = temporary.newFolder("retry-classes").toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString()));
        for (String name : List.of("Driver", "Bumper", "Confirmations")) {
            Files.copy(fixtures.resolve(name + ".java.txt"), drivers.resolve(name + ".java"));
            arguments.add(drivers.resolve(name + ".java").toString());
        }
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        return new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    }

    /** Runs every test of a native suite (each one, even after a failure); returns the failed tests and their messages. */
    private Map<String, String> nativeFailures(Path source, Path suite, int expected) throws Throwable {
        var output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFolder().toPath().resolve(generated.className() + ".java");
        Files.writeString(testJava, generated.javaSource());
        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var failures = new LinkedHashMap<String, String>();
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                executed++;
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    failures.put(method.getName(), String.valueOf(failure.getCause()));
                }
            }
            assertEquals(expected, executed);
        } finally {
            thread.setContextClassLoader(previous);
        }
        return failures;
    }
}
