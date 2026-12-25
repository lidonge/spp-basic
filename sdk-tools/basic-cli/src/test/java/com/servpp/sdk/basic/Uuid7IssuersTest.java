package com.servpp.sdk.basic;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * number() issues UUIDv7 text (RFC 9562, method 1: a 12-bit counter in rand_a, monotonic inside one process). Each target
 * carries its own copy of the generator, because generated code cannot depend on the runtime of another target. This test
 * pins them to one text, one fixed vector and one behaviour, and fails if some other generator appears.
 */
public class Uuid7IssuersTest {
    static final Path ROOT = Path.of("../..");
    static final Path APPFRAME = ROOT.resolve("appframe/src/main/java/com/servpp/service/runtime/BusinessNumbering.java");
    static final Path NUMBER_SERVICE = Path.of("src/main/resources/spring-mybatis/NumberService.java");
    static final Path SPRING_MEMBERS = Path.of("src/main/resources/spring-mybatis/SppMembers.java");
    static final Path TS_NUMBERS = Path.of("src/main/resources/ts-nest/src/numbers.ts");
    static final String VECTOR = "01234567-89ab-7cde-8123-456789abcdef";
    static final long VECTOR_STAMP = (0x0123456789ABL << 12) | 0xCDEL;
    static final long VECTOR_RANDOM = 0x0123456789ABCDEFL;
    static final Pattern V7 = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** The generator block of a host: the lines between the markers, without indentation. */
    public static String block(Path file) throws Exception {
        String text = Files.readString(file);
        int begin = text.indexOf("uuid7:begin");
        int end = text.indexOf("uuid7:end");
        assertTrue(file + " has the generator block markers", begin >= 0 && end > begin);
        begin = text.indexOf('\n', begin) + 1;
        end = text.lastIndexOf('\n', end);
        return text.substring(begin, end).lines().map(String::strip).filter(line -> !line.isEmpty())
                .collect(Collectors.joining("\n"));
    }

    /** Compiles a block as a nested class of a probe and returns a factory for issuers. */
    public static Issuers compile(Path directory, String block) throws Exception {
        Path source = directory.resolve("Probe.java");
        Files.writeString(source, "public class Probe {\n" + block + "\n}\n");
        var diagnostics = new ByteArrayOutputStream();
        int status = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
                "-d", directory.toString(), source.toString());
        assertEquals(diagnostics.toString(), 0, status);
        var loader = new URLClassLoader(new URL[]{directory.toUri().toURL()}, Uuid7IssuersTest.class.getClassLoader());
        Class<?> type = loader.loadClass("Probe$Uuid7");
        Constructor<?> constructor = type.getDeclaredConstructor(LongSupplier.class, LongSupplier.class);
        constructor.setAccessible(true);
        Method next = type.getDeclaredMethod("next");
        next.setAccessible(true);
        Method format = type.getDeclaredMethod("format", long.class, long.class);
        format.setAccessible(true);
        return new Issuers(constructor, next, format);
    }

    public record Issuers(Constructor<?> constructor, Method next, Method format) {
        public String format(long stamp, long random) throws Exception { return (String) format.invoke(null, stamp, random); }
        public Issuer issuer(LongSupplier clock, LongSupplier random) throws Exception {
            Object instance = constructor.newInstance(clock, random);
            return () -> {
                try { return (String) next.invoke(instance); } catch (Exception e) { throw new IllegalStateException(e); }
            };
        }
    }

    public interface Issuer { String next(); }

    private Issuers pinned() throws Exception {
        return compile(temporary.newFolder().toPath(), block(APPFRAME));
    }

    @Test public void everyJavaTargetCarriesTheSameGeneratorText() throws Exception {
        String reference = block(APPFRAME);
        assertEquals(reference, block(NUMBER_SERVICE));
        assertEquals(reference, block(SPRING_MEMBERS));
    }

    @Test public void theFixedVectorIsTheSameInEveryJavaCopy() throws Exception {
        for (Path host : List.of(APPFRAME, NUMBER_SERVICE, SPRING_MEMBERS))
            assertEquals(host.toString(), VECTOR, compile(temporary.newFolder().toPath(), block(host)).format(VECTOR_STAMP, VECTOR_RANDOM));
    }

    @Test public void theFixedVectorIsTheSameInTypeScript() throws Exception {
        assertEquals(VECTOR, scriptLines("console.log(formatUuid7(" + VECTOR_STAMP + "n, Uint8Array.from([0x01,0x23,0x45,0x67,0x89,0xab,0xcd,0xef])));").get(0));
    }

    /** The scripted clock: a burst inside one millisecond past the counter's limit, a clock that steps back, a jump ahead. */
    static List<Long> clockTrace() {
        long start = 1_700_000_000_000L;
        var trace = new ArrayList<Long>();
        for (int i = 0; i < 4100; i++) trace.add(start);
        for (int i = 0; i < 3; i++) trace.add(start - 50);
        for (int i = 0; i < 2; i++) trace.add(start + 10);
        return trace;
    }

    @Test public void burstsRegressionsAndJumpsIssueIncreasingNumbers() throws Exception {
        var trace = clockTrace();
        var cursor = new int[1];
        var issuer = pinned().issuer(() -> trace.get(cursor[0]), () -> VECTOR_RANDOM);
        var issued = new ArrayList<String>();
        for (cursor[0] = 0; cursor[0] < trace.size(); cursor[0]++) issued.add(issuer.next());
        long start = trace.get(0);
        for (int i = 0; i < issued.size(); i++) {
            UUID parsed = UUID.fromString(issued.get(i));
            assertEquals(7, parsed.version());
            assertEquals(2, parsed.variant());
            assertTrue(V7.matcher(issued.get(i)).matches());
            if (i > 0) assertTrue("strictly increasing at " + i, issued.get(i).compareTo(issued.get(i - 1)) > 0);
        }
        assertEquals(start, parsed(issued.get(0)));
        assertEquals(start, parsed(issued.get(4095)));
        assertEquals("the 4097th number of one millisecond carries into the millisecond", start + 1, parsed(issued.get(4096)));
        assertEquals("a clock that steps back does not move the time back", start + 1, parsed(issued.get(4102)));
        assertEquals("a clock that moves ahead is followed", start + 10, parsed(issued.get(4103)));
        assertEquals("the counter restarts at zero on a new millisecond", 0, counter(issued.get(4103)));
        assertEquals(4095, counter(issued.get(4095)));
    }

    @Test public void theScriptedClockIssuesTheSameNumbersInJavaAndTypeScript() throws Exception {
        var trace = clockTrace();
        var cursor = new int[1];
        var issuer = pinned().issuer(() -> trace.get(cursor[0]), () -> VECTOR_RANDOM);
        var java = new ArrayList<String>();
        for (cursor[0] = 0; cursor[0] < trace.size(); cursor[0]++) java.add(issuer.next());
        String script = "const trace = [" + trace.stream().map(String::valueOf).collect(Collectors.joining(",")) + "];"
                + "let at = 0; const next = createUuid7(() => trace[at], (bytes) => bytes.set([0x01,0x23,0x45,0x67,0x89,0xab,0xcd,0xef]));"
                + "for (at = 0; at < trace.length; at++) console.log(next());";
        assertEquals(java, scriptLines(script));
    }

    @Test public void concurrentIssueIsUniqueAndIncreasesPerThread() throws Exception {
        var issuer = pinned().issuer(System::currentTimeMillis, new java.security.SecureRandom()::nextLong);
        int threads = 8, each = 20_000;
        var seen = ConcurrentHashMap.<String>newKeySet();
        var failures = new ArrayList<String>();
        var start = new CountDownLatch(1);
        var workers = new ArrayList<Thread>();
        for (int t = 0; t < threads; t++) {
            var worker = new Thread(() -> {
                try {
                    start.await();
                    String previous = null;
                    for (int i = 0; i < each; i++) {
                        String number = issuer.next();
                        if (previous != null && number.compareTo(previous) <= 0) synchronized (failures) { failures.add(previous + " >= " + number); }
                        if (!seen.add(number)) synchronized (failures) { failures.add("duplicate " + number); }
                        previous = number;
                    }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            workers.add(worker);
            worker.start();
        }
        start.countDown();
        for (var worker : workers) worker.join();
        assertEquals(failures.stream().limit(3).toList().toString(), 0, failures.size());
        assertEquals(threads * each, seen.size());
    }

    @Test public void theRandomBitsComeFromASecureSource() throws Exception {
        for (Path host : List.of(APPFRAME, NUMBER_SERVICE, SPRING_MEMBERS)) {
            String text = Files.readString(host);
            assertTrue(host + " uses SecureRandom", text.contains("java.security.SecureRandom"));
            assertFalse(host + " must not use a predictable generator", text.contains("ThreadLocalRandom") || text.contains("Math.random")
                    || text.contains("new java.util.Random") || text.contains("new Random"));
        }
        String ts = Files.readString(TS_NUMBERS);
        assertTrue(ts.contains("randomFillSync"));
        assertFalse(ts.contains("Math.random"));
    }

    @Test public void theNumberServiceIssuesVersion7WithItsPrefix() throws Exception {
        Path directory = temporary.newFolder().toPath();
        Files.copy(NUMBER_SERVICE, directory.resolve("NumberService.java"));
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
                "-d", directory.toString(), directory.resolve("NumberService.java").toString()));
        try (var loader = new URLClassLoader(new URL[]{directory.toUri().toURL()})) {
            Method assign = loader.loadClass("NumberService").getMethod("assign", String.class, String.class);
            assertEquals("kept", assign.invoke(null, "kept", "EV"));
            String number = (String) assign.invoke(null, "  ", "EV");
            assertTrue(number, number.startsWith("EV-"));
            assertTrue(number, V7.matcher(number.substring(3)).matches());
        }
    }

    public static class Owner extends com.servpp.service.ngr.TestModel {
        private String code;
        public String getCode() { return code; }
        public void setCode(String value) { code = value; }
    }

    @Test public void theNativeBusinessNumberIsVersion7() throws Exception {
        var owner = new Owner();
        com.servpp.service.runtime.BusinessNumbering.assign(owner, "code", "EV");
        assertTrue(owner.getCode(), owner.getCode().startsWith("EV-"));
        assertTrue(owner.getCode(), V7.matcher(owner.getCode().substring(3)).matches());
        String issued = owner.getCode();
        com.servpp.service.runtime.BusinessNumbering.assign(owner, "code", "EV");
        assertEquals("a number already there is kept", issued, owner.getCode());
    }


    @Test public void theSpringMemberNumberKeepsItsPreconditionsAndIssuesInProcess() throws Exception {
        String text = Files.readString(SPRING_MEMBERS);
        int begin = text.indexOf("public static String number(List<?> list, String current, String prefix)");
        assertTrue(begin >= 0);
        String body = text.substring(begin, text.indexOf("\n    }\n", begin));
        assertTrue(body, body.contains("current != null && !current.isBlank()"));
        assertTrue(body, body.contains("MEMBER_TRANSACTION_REQUIRED") && body.contains("isActualTransactionActive"));
        assertTrue(body, body.contains("ISSUER.next()"));
        assertFalse(body, body.contains("jdbc") || body.contains("allocate"));
    }

    @Test public void aRemoteMemberStoreWithoutANumberingOfItsOwnIssuesVersion7() {
        var store = new com.servpp.service.transaction.QuantumMemberStore() {
            @Override public List<Member> members(String collection, String owner, String key) { return List.of(); }
            @Override public void change(com.servpp.service.transaction.TransactionContext context, String collection, String owner,
                    String type, String key, Object order, boolean unique, List<String> attributes, Object value, Object version,
                    boolean add) { }
            @Override public void populate(Object target, String detail) { }
        };
        String number = store.number("EV");
        assertTrue(number, number.startsWith("EV-"));
        assertTrue(number, V7.matcher(number.substring(3)).matches());
    }

    @Test public void theNativeMemberNumberKeepsItsPreconditionsAndIssuesInProcess() throws Exception {
        String text = Files.readString(ROOT.resolve("appframe/src/main/java/com/servpp/service/repository/JdbcMembers.java"));
        assertTrue(text.contains("MEMBER_TRANSACTION_REQUIRED"));
        assertTrue(text.contains("BusinessNumbering.number(prefix)"));
        assertTrue("a remote store's default issues in process",
                Files.readString(ROOT.resolve("appframe/src/main/java/com/servpp/service/transaction/QuantumMemberStore.java"))
                        .contains("default String number(String prefix)"));
    }

    /** ts-nest numbers an explicit insert (see TsStorageGapsTest, which runs it) and does not accept number() on a += service. */
    @Test public void theTypeScriptMemberEmitterNumbersWithUuid7() throws Exception {
        String members = Files.readString(Path.of("src/main/java/com/servpp/sdk/basic/TsMembers.java"));
        assertTrue(members.contains("append(\" + uuid7();\\n\")"));
        assertFalse(members.contains("gen_random_uuid"));
    }

    /** The Spring template of += numbering is compiled and executed only with -Dspp.spring.verifyGeneratedProjects=true. */
    @Test public void aGeneratedSpringProjectFillsABlankMemberNumberWithAVersion7() throws Exception {
        var from = Path.of("src/test/resources/ngr-gaps/members");
        var source = temporary.newFolder().toPath();
        for (String name : new String[]{"book.spp", "book.phy", "book.app", "book.spptest"})
            Files.copy(from.resolve(name), source.resolve(name));
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        String members;
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            members = Files.readString(files.filter(f -> f.getFileName().toString().equals("SppMembers.java")).findFirst().orElseThrow());
        }
        assertTrue(members.contains("ISSUER.next()"));
        assertFalse(members.contains("gen_random_uuid") || members.contains("random_uuid"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/book/MemberNumberSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/MemberNumberSpringTest.java"), test);
            SpringTargetTest.verify(output);
            String log = Files.readString(output.resolve("verify.log"));
            assertTrue(log, log.contains("MemberNumberSpringTest"));
            log.lines().filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[member-number spring-mybatis] " + line));
        }
    }

    @Test public void noOtherNumberGeneratorExists() throws Exception {
        var found = new ArrayList<String>();
        for (Path module : List.of(ROOT.resolve("appframe/src/main"), ROOT.resolve("lang/src/main"), Path.of("src/main"))) {
            try (var files = Files.walk(module)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    String text = Files.readString(file);
                    for (String generator : List.of("gen_random_uuid", "random_uuid()", "uuid()", "MEMBER_NUMBER_MISSING"))
                        if (text.contains(generator)) found.add(file + " " + generator);
                }
            }
        }
        assertEquals("a database or other generator for number() is back: " + found, List.of(), found);
        for (Path host : List.of(APPFRAME, NUMBER_SERVICE))
            assertFalse(host + " numbers with a random UUID", Files.readString(host).contains("randomUUID"));
        String members = Files.readString(ROOT.resolve("appframe/src/main/java/com/servpp/service/repository/JdbcMembers.java"));
        assertFalse("JdbcMembers keeps no allocator of its own", members.contains("allocate("));
        for (String emitter : List.of("TsScenarios", "TsMembers")) {
            String text = Files.readString(Path.of("src/main/java/com/servpp/sdk/basic/" + emitter + ".java"));
            assertFalse(emitter + " numbers with randomUUID or SQL", text.contains("+ randomUUID()") || text.contains("gen_random_uuid"));
        }
    }

    private static long parsed(String number) { return Long.parseLong(number.replace("-", "").substring(0, 12), 16); }
    private static int counter(String number) { return Integer.parseInt(number.substring(15, 18), 16); }

    /** Runs a script against the TypeScript generator under node (type stripping); skipped where node is too old. */
    private List<String> scriptLines(String body) throws Exception {
        var version = new ProcessBuilder("node", "-p", "process.versions.node.split('.')[0]").redirectErrorStream(true);
        Process probe;
        try { probe = version.start(); } catch (java.io.IOException e) { assumeTrue("node is not installed", false); return List.of(); }
        String major = new String(probe.getInputStream().readAllBytes()).strip();
        probe.waitFor();
        assumeTrue("node 22 or newer is required, found " + major, major.matches("\\d+") && Integer.parseInt(major) >= 22);
        Path directory = temporary.newFolder().toPath();
        Files.copy(TS_NUMBERS, directory.resolve("numbers.ts"));
        Files.writeString(directory.resolve("probe.mts"),
                "import { createUuid7, formatUuid7 } from './numbers.ts';\n" + body + "\n");
        Process node = new ProcessBuilder("node", "--experimental-strip-types", "--no-warnings", "probe.mts")
                .directory(directory.toFile()).redirectErrorStream(true).start();
        String output = new String(node.getInputStream().readAllBytes());
        assertEquals(output, 0, node.waitFor());
        return output.lines().toList();
    }
}
