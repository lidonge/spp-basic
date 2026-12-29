package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/** Run each scenario independently so a failure on one target cannot hide the others. */
@RunWith(Parameterized.class)
public class ScenarioBoundaryTest {
    @Parameterized.Parameters(name = "{0}")
    public static List<String> targets() { return List.of("native", "spring-mybatis", "ts-nest"); }

    @Parameterized.Parameter public String target;
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture(String name, String domain) throws Exception {
        Path dir = temporary.newFolder(name).toPath();
        for (String ext : List.of(".spp", ".app", ".phy")) {
            Path file = Path.of("src/test/resources", name, domain + ext);
            if (Files.exists(file)) Files.copy(file, dir.resolve(file.getFileName()));
        }
        return dir;
    }

    private void check(String message, Path source, String domain, String cases) throws Throwable {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (target.equals("ts-nest")) assumeTrue("PostgreSQL required", url != null && !url.isBlank());
        if (target.equals("spring-mybatis")) assumeTrue(Boolean.getBoolean("spp.spring.verifyGeneratedProjects"));
        Path suite = source.resolve(domain + ".spptest");
        Files.writeString(suite, "domain " + domain + ";\napplication " + domain + "App;\n" + cases);
        int count = (int) cases.lines().filter(line -> line.startsWith("test ")).count();
        Path out = temporary.newFolder().toPath().resolve(target);
        try {
            if (target.equals("native")) {
                assertEquals(count, FailRestoreNativeTest.runNativeSuite(temporary, source, suite));
                return;
            }
            Main.run(new String[]{"build", "--target", target, "--source", source.toString(),
                    "--tests", source.toString(), "--environment", "develop", "--out", out.toString()});
            if (target.equals("spring-mybatis")) {
                SpringTargetTest.verify(out);
                assertEquals(count, DateTimeTargetsTest.springSuiteTests(out, domain));
            } else {
                FailRestoreTsTargetTest.run(out, url, source.getFileName().toString(), count);
            }
        } catch (Exception | AssertionError failure) {
            if (target.equals("ts-nest") && Files.exists(out.resolve("run.log"))) {
                Files.readString(out.resolve("run.log")).lines()
                        .filter(line -> line.contains("Tests") && line.contains("failed"))
                        .forEach(line -> System.out.println("[" + source.getFileName() + " ts-nest on PostgreSQL] " + line.strip()));
            }
            throw new AssertionError(message + " [" + target + "] " + failure.getMessage(), failure);
        }
    }

    private static String shelfRead(String operation, String code, String initial, String member,
                                    boolean reload, String expected) {
        return """
                test "%1$s %2$s" scenario %1$s {
                    request openShelf { batch = { id = "%2$s" }; shelf = { code = "%2$s"; money = 6.00; %3$s } }
                    expect accepted;
                    %4$s
                    request %1$s { batch = { id = "%2$s" }; line = { shelf = "%2$s" } }
                    expect accepted;
                    %5$s
                    %6$s
                }
                """.formatted(operation, code, initial, member.isEmpty() ? "" : """
                request addBlock { batch = { id = "%1$s" }; line = { shelf = "%1$s" }; block = { blockNo = "%2$s"; pos = 1; bonus = 0.00 } }
                expect accepted;""".formatted(code, member), reload ? """
                request showShelf { batch = { id = "%1$s" }; line = { shelf = "%1$s" } }
                expect accepted;""".formatted(code) : "", expected);
    }

    @Test public void emptySelectionKeepsNullableAmountsEmpty() throws Throwable {
        StringBuilder cases = new StringBuilder();
        int id = 0;
        for (String op : List.of("typesRead", "typesLastRead", "minAllRead", "maxAllRead")) {
            String member = op.startsWith("types") ? "1" : "";
            for (boolean reload : List.of(false, true)) {
                cases.append(shelfRead(op, "K" + id++, "opt = 5.00", member, reload,
                        "expect reply.shelf.money == 0; expect reply.shelf.opt == null;"));
            }
        }
        cases.append(shelfRead("typesRead", "Z", "opt = 5.00", "9", true,
                "expect reply.shelf.opt != null; expect reply.shelf.opt == 0;"));
        check("an empty selection must leave a nullable decimal empty",
                fixture("empty-first-field", "racks"), "racks", cases.toString());
    }

    private Path withCalculation(String body) throws Exception {
        Path dir = fixture("empty-first-field", "racks");
        Path spp = dir.resolve("racks.spp");
        String text = Files.readString(spp);
        int start = text.indexOf('{', text.indexOf("atomic calculate readTypes("));
        Files.writeString(spp, text.substring(0, start + 1) + body + text.substring(text.indexOf('}', start)));
        return dir;
    }

    @Test public void ordinaryDecimalLocalDefaultsToZero() throws Throwable {
        check("an uninitialized decimal local must read as zero",
                withCalculation("decimal(15,2) x; shelf.money = x; shelf.opt = x;"), "racks",
                shelfRead("typesRead", "U", "opt = 5.00", "", false,
                        "expect reply.shelf.money == 0; expect reply.shelf.opt != null; expect reply.shelf.opt == 0;"));
    }

    @Test public void ordinaryDecimalLocalConvertsAnEmptyValueToZero() throws Throwable {
        check("assigning null to an ordinary decimal local must produce zero",
                withCalculation("decimal(15,2) x = shelf.opt; shelf.opt = x;"), "racks",
                shelfRead("typesRead", "E", "opt = null", "", false,
                        "expect reply.shelf.opt != null; expect reply.shelf.opt == 0;"));
    }

    @Test public void conditionalKeepsAnEmptyNullableBranch() throws Throwable {
        check("a conditional must preserve the selected empty amount",
                withCalculation("shelf.opt = shelf.flag ? shelf.blocks[blockNo == MISSING].first.bonus : 1.00;"), "racks",
                shelfRead("typesRead", "C", "opt = 5.00; flag = true", "1", false, "expect reply.shelf.opt == null;"));
    }

    @Test public void instantsUsedOnlyInExpressionsStillCompare() throws Throwable {
        Path dir = temporary.newFolder("expression-instants").toPath();
        Files.writeString(dir.resolve("clocks.spp"), """
                domain clocks;
                Contract Stamp short stamp { String start; String finish; boolean before; }
                atomic calculate compare(Stamp) { stamp.before = DateTime(stamp.start) < DateTime(stamp.finish); }
                Scenario compareStamp(Stamp) { compare; }
                """);
        Files.writeString(dir.resolve("clocks.app"), """
                domain clocks;
                application clocksApp { environment develop { deploy clocks; } }
                scope { local { compareStamp; } }
                """);
        check("DateTime expressions must compile without a DateTime field", dir, "clocks", """
                test "compare two parsed UTC instants" scenario compareStamp {
                    request { stamp = { start = "2026-12-10T10:00:00Z"; finish = "2026-12-10T10:00:01Z" } }
                    expect accepted;
                    expect reply.stamp.before == true;
                }
                """);
    }

    private Path instants() throws Exception {
        Path dir = fixture("datetime-instants", "instants");
        Path app = dir.resolve("instants.app");
        Files.writeString(app, Files.readString(app).replace("environment testing", "environment develop"));
        String phy = Files.readString(Path.of("src/test/resources/empty-first-field/racks.phy"));
        Files.writeString(dir.resolve("instants.phy"), phy.replace("domain racks", "domain instants")
                .replace("localDatabase", "instantsResource").replace("empty_first_field", "instants"));
        return dir;
    }

    @Test public void subtractsAParsedInstant() throws Throwable {
        Path dir = instants();
        Path spp = dir.resolve("instants.spp");
        Files.writeString(spp, Files.readString(spp).replace("(stamp.other - stamp.at) / stamp.k seconds",
                "(stamp.other - DateTime(stamp.text)) / 1 second"));
        check("subtracting a parsed instant must give one second", dir, "instants", """
                test "subtract a parsed instant" scenario spanStamp {
                    request { stamp = { code = "d"; at = "2026-12-10T10:00:00Z"; other = "2026-12-10T10:00:01Z"; text = "2026-12-10T10:00:00Z" } }
                    expect accepted;
                    expect reply.stamp.perK == 1;
                }
                """);
    }

    @Test public void copiedEmptyParticipantStillRejectsAFieldRead() throws Throwable {
        Path dir = fixture("empty-first-local", "racks");
        Path spp = dir.resolve("racks.spp");
        Files.writeString(spp, Files.readString(spp).replace("if (c == null) { shelf.revs = 9; }", "shelf.revs = c.amount;"));
        check("reading through the copy must reject PARTICIPANT_MISSING", dir, "racks", """
                test "read through a copy of an empty first" scenario wholeRead {
                    request openShelf { batch = { id = "LA" }; shelf = { code = "LA"; revs = 1 } }
                    expect accepted;
                    request wholeRead { batch = { id = "LA" }; line = { shelf = "LA" } }
                    expect rejected PARTICIPANT_MISSING;
                    request showShelf { batch = { id = "LA" }; line = { shelf = "LA" } }
                    expect accepted;
                    expect reply.shelf.revs == 1;
                }
                """);
    }

    @Test public void conditionalCopiesKeepTheEmptyParticipantCheck() throws Throwable {
        Path dir = withCalculation("""
                Block a = shelf.blocks[blockNo == MISSING].first;
                Block b = shelf.flag ? a : shelf.blocks[blockNo == "other"].last;
                if (b == null && shelf.small == 1) { shelf.revs = 8; }
                else { shelf.revs = b.amount; }
                """);
        StringBuilder cases = new StringBuilder();
        for (boolean left : List.of(true, false)) {
            String code = left ? "L" : "R";
            cases.append("""
                    test "read empty conditional %1$s" scenario typesRead {
                        request openShelf { batch = { id = "%1$s" }; shelf = { code = "%1$s"; revs = 1; flag = %2$s } }
                        expect accepted;
                        request typesRead { batch = { id = "%1$s" }; line = { shelf = "%1$s" } }
                        expect rejected PARTICIPANT_MISSING;
                        request showShelf { batch = { id = "%1$s" }; line = { shelf = "%1$s" } }
                        expect accepted;
                        expect reply.shelf.revs == 1;
                    }
                    """.formatted(code, left));
        }
        cases.append(shelfRead("typesRead", "G", "small = 1; flag = true", "", false, "expect reply.shelf.revs == 8;"));
        check("either branch can select a missing participant", dir, "racks", cases.toString());
    }

    @Test public void directDivisionRoundsHalfDownByMagnitude() throws Throwable {
        Path dir = withCalculation("shelf.money = shelf.small / shelf.qtyNon;");
        Path rules = dir.resolve("racks.spp");
        Files.writeString(rules, Files.readString(rules).replace("decimal(15,2) money;", "decimal(5,2,HALF_DOWN) money;"));
        check("HALF_DOWN rounds above half away from zero and ties toward zero", dir, "racks",
                shelfRead("typesRead", "P", "small = 2; qtyNon = 3", "", true, "expect reply.shelf.money == 0.67;")
                + shelfRead("typesRead", "N", "small = -2; qtyNon = 3", "", true, "expect reply.shelf.money == -0.67;")
                + shelfRead("typesRead", "T", "small = 1; qtyNon = 8", "", true, "expect reply.shelf.money == 0.12;"));
    }

    @Test public void durationDivisorBeyondSignedMilliseconds() throws Throwable {
        check("match the Java rejection for a divisor beyond signed milliseconds", instants(), "instants", """
                test "divisor overflows when scaled to milliseconds" scenario spanStamp {
                    request { stamp = { code = "big"; at = "2026-12-10T10:00:00Z"; other = "2026-12-10T10:00:01Z"; k = 10000000000000000 } }
                    expect rejected SPP_DATE_AMOUNT;
                }
                """);
    }
}
