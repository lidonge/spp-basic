package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The projection branch of an explicit APP {@code persist ... upsert} of a role
 * played by an entity (projectRole copy, writeBack copy=true) writes back the changed member on native; Spring and TS
 * refuse the projected role write at build time with their codes. Suite resources/member-upsert-projection.
 */
public class MemberWriteBackUpsertProjectionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-upsert-projection").toAbsolutePath(); }

    // Keep the loaded-member write in isolation. The same service also has a request-only caller in the fixture.
    static Path loadedOnly(TemporaryFolder temporary, Path fixture) throws Exception {
        Path source = temporary.newFolder().toPath();
        Files.copy(fixture.resolve("racks.phy"), source.resolve("racks.phy"));
        Files.write(source.resolve("racks.spp"), Files.readAllLines(fixture.resolve("racks.spp")).stream()
                .filter(line -> !line.startsWith("Scenario saveSlot(")).toList());
        Files.writeString(source.resolve("racks.app"), Files.readString(fixture.resolve("racks.app")).replace(" saveSlot;", ""));
        return source;
    }

    @Test public void projectionThroughALoopRequiresAStoredCollection() throws Exception {
        Path source = loadedOnly(temporary, fixture());
        Path spp = source.resolve("racks.spp");
        Path app = source.resolve("racks.app");
        Files.writeString(app, Files.readString(app).replace("bumpStored;", "saveSlots;")
                .replace("persist slot", "optional repository slots where (code == slots.code) loadSlots;\n    persist slot"));
        String model = Files.readString(spp).replace("take Line as Slot { String code = shelf; }", "")
                .replaceAll("(?m)^Scenario bumpStored.*$", "") + """
                atomic query loadSlots(Slot[]);
                atomic check checkSlot(Slot) { require(slot.code != BLANK, Problem.EMPTY); }
                Enum Problem { EMPTY }
                Scenario saveSlots(Batch, Slot[]) {
                    transaction {
                        loadSlots;
                        for (entry : slots, max 3) {
                            checkSlot(entry);
                            storeSlot(entry);
                        }
                    }
                }
                """;
        Files.writeString(spp, model);
        var valid = GraphPathPayloadTest.cli(temporary.getRoot().toPath(), "check", "--source", source.toString(),
                "--environment", "develop", "--format", "json");
        Files.writeString(spp, model.replace("loadSlots;", ""));
        var invalid = GraphPathPayloadTest.cli(temporary.getRoot().toPath(), "check", "--source", source.toString(),
                "--environment", "develop", "--format", "json");
        assertEquals(invalid.output(), 2, invalid.exit());
        assertTrue(invalid.output(), invalid.output().contains("STORED_COLLECTION_OWNER_UNSUPPORTED")
                && invalid.output().contains("Scenario saveSlots calls storeSlot"));
        assertEquals(valid.output(), 0, valid.exit());
    }

    // Each element is loaded, checked and stored in turn: the element's own load hydrates its members.
    @Test public void aLoopThatLoadsEachElementBeforeStoringItIsAccepted() throws Exception {
        Path source = loadedOnly(temporary, fixture());
        Path spp = source.resolve("racks.spp");
        Path app = source.resolve("racks.app");
        Files.writeString(app, Files.readString(app).replace("bumpStored;", "saveSlots;")
                .replace("persist slot", "optional repository slot where (code == slot.code) loadSlot;\n    persist slot"));
        String model = Files.readString(spp).replace("take Line as Slot { String code = shelf; }", "")
                .replaceAll("(?m)^Scenario bumpStored.*$", "") + """
                atomic query loadSlot(Slot);
                atomic check checkSlot(Slot) { require(slot.code != BLANK, Problem.EMPTY); }
                atomic calculate countSlot(Slot, Batch) { batch.count = batch.count + 1; }
                atomic check checkRoom(Batch) { require(batch.count < 3, Problem.EMPTY); }
                Enum Problem { EMPTY }
                Scenario saveSlots(Batch, Slot[]) {
                    transaction {
                        for (entry : slots, max 3) {
                            loadSlot(entry);
                            checkSlot(entry);
                            countSlot(entry, batch);
                            checkRoom(batch);
                            storeSlot(entry);
                        }
                    }
                }
                """;
        model = model.replace("Contract Batch { String id; }", "Contract Batch { String id; long count; }");
        Files.writeString(spp, model);
        var valid = GraphPathPayloadTest.cli(temporary.getRoot().toPath(), "check", "--source", source.toString(),
                "--environment", "develop", "--format", "json");
        assertEquals(valid.output(), 0, valid.exit());
    }

    @Test public void projectedInsertRefusesRequestMembersOnEveryTarget() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String file : new String[]{"racks.spp", "racks.phy"}) Files.copy(fixture().resolve(file), source.resolve(file));
        Files.writeString(source.resolve("racks.app"), Files.readString(fixture().resolve("racks.app"))
                .replace("persist slot upsert", "persist slot insert"));
        assertRequestMembersRefused(temporary, source, "insert");
    }

    @Test public void projectedInsertIfAbsentRefusesRequestMembersOnEveryTarget() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String file : new String[]{"racks.spp", "racks.phy"}) Files.copy(fixture().resolve(file), source.resolve(file));
        Files.writeString(source.resolve("racks.app"), Files.readString(fixture().resolve("racks.app"))
                .replace("persist slot upsert", "persist slot insertIfAbsent"));
        assertRequestMembersRefused(temporary, source, "insertIfAbsent");
    }

    @Test public void projectedUpsertRefusesRequestMembersOnEveryTarget() throws Exception {
        assertRequestMembersRefused(temporary, fixture(), "upsert");
    }

    @Test public void projectedUpsertRefusesRequestMembersAcrossDomainsOnEveryTarget() throws Exception {
        assertRequestMembersRefused(temporary, fixture().resolveSibling("member-upsert-cross-domain"), "upsert");
    }

    @Test public void checkReportsTheOwnerCodeAtTheRequestWrite() throws Exception {
        var run = GraphPathPayloadTest.cli(temporary.getRoot().toPath(), "check", "--source", fixture().toString(),
                "--environment", "develop", "--format", "json");
        assertEquals(run.output(), 2, run.exit());
        var error = new ObjectMapper().readTree(run.output().lines()
                .filter(line -> line.contains("STORED_COLLECTION_OWNER_UNSUPPORTED")).findFirst().orElseThrow());
        assertEquals("STORED_COLLECTION_OWNER_UNSUPPORTED", error.path("code").asText());
        assertEquals("racks.spp", error.path("file").asText());
        assertTrue(error.toString(), error.path("message").asText().contains("saveSlot"));
    }

    static void assertRequestMembersRefused(TemporaryFolder temporary, Path source, String operation) throws Exception {
        for (String target : new String[]{"native", "spring-mybatis", "ts-nest"}) {
            Path out = temporary.newFolder().toPath().resolve(target);
            var run = target.equals("native")
                    ? GraphPathPayloadTest.cli(out, "generate", "--source", source.toString(), "--output", out.toString(), "--environment", "develop")
                    : GraphPathPayloadTest.cli(out, "build", "--target", target, "--source", source.toString(), "--out", out.toString(), "--environment", "develop");
            assertTrue(target + ": " + run.output(), run.exit() != 0
                    && run.output().contains("[STORED_COLLECTION_OWNER_UNSUPPORTED]")
                    && run.output().contains("Scenario saveSlot calls storeSlot to " + operation)
                    && run.output().contains("Slot.blocks") && run.output().contains("Shelf.blocks")
                    && !run.output().contains("Scenario bumpStored calls storeSlot"));
        }
    }

    @Test public void aMemberChangedThroughAProjectedRoleUpsertIsStoredOnNative() throws Throwable {
        Path source = loadedOnly(temporary, fixture());
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, source, fixture().resolve("racks.spptest")));
    }

    @Test public void springAndTsRefuseTheProjectedRoleUpsertWithTheirCodes() throws Exception {
        Path source = loadedOnly(temporary, fixture());
        for (String target : new String[]{"spring-mybatis", "ts-nest"}) {
            Path out = temporary.newFolder().toPath().resolve(target);
            Exception failure = assertThrows(Exception.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", source.toString(), "--environment", "develop", "--out", out.toString()}));
            String expected = target.startsWith("spring") ? "SPRING_TARGET_UNSUPPORTED" : "TS_TARGET_UNSUPPORTED";
            assertTrue(String.valueOf(failure), failure instanceof com.servpp.sdk.CompilationException);
            assertEquals(String.valueOf(failure), expected, ((com.servpp.sdk.CompilationException) failure).code());
        }
    }
}
