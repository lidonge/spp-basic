package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** A same-domain played role may use the built-in update; the player does the persistence. */
public class PlayedRoleUpdateTest {
    private static final String MODEL = "domain shop; Entity Item { business(\"Item id\") String id; long qty; String note; } "
            + "Role Slot { String id; long qty; } Contract Seed { String text; } ";

    private List<String> check(String scenarioBody, String play) throws Exception {
        var path = Files.createTempFile("played-role-update", ".spp");
        var app = Files.createTempFile("played-role-update", ".app");
        try {
            Files.writeString(path, MODEL + scenarioBody);
            var project = new SppProject();
            var handler = (com.servpp.lang.general.SppGeneralHandler) new SppCompiler(path.toFile(), project).compile();
            var domain = project.getDomain("shop");
            domain.generateDefaultServices(handler);
            domain.prepareImplicitParticipantServices();
            Files.writeString(app, "domain shop; tables entities { table ITEMS(Item) { primarykey(Item.id); } } scope { local {} } "
                    + play + " phy { repository records { adapter jdbcObjectRepository; config default = true; config persistenceMode = AT; "
                    + "config persistenceResource = records; config datasourceUrl = \"jdbc:h2:mem:played-role-update\"; "
                    + "config driverClassName = \"org.h2.Driver\"; } }");
            new AppCompiler(app.toFile(), project).compile();
            return domain.validateAppDeclarations();
        } finally { Files.deleteIfExists(path); Files.deleteIfExists(app); }
    }

    private static final String PLAY = "play Slot by shop.Item { id = id; qty = qty; }";
    private static String scenario(String writes) {
        return "Scenario serial change(Item, Slot, Seed) { findItem; identify(item); findSlot by Item; transaction { " + writes + " } }";
    }

    @Test public void updateIsAcceptedAndWritesThePlayerTable() throws Exception {
        var errors = check(scenario("updateSlot;"), PLAY);
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void insertAndDeleteStayRefused() throws Exception {
        for (String operation : List.of("insertSlot", "deleteSlot")) {
            var errors = check(scenario(operation + ";"), PLAY);
            assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("only use update")));
        }
    }

    @Test public void theRoleMustMapThePlayerPrimaryKey() throws Exception {
        var errors = check(scenario("updateSlot;"), "play Slot by shop.Item { qty = qty; }");
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("map the primary key")));
    }

    @Test public void twoWritesToOneRowAreRefused() throws Exception {
        var errors = check(scenario("updateSlot; updateItem;"), PLAY);
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("two writes to one row")));
        // A single role update is accepted.
        var fine = check(scenario("updateSlot;"), PLAY);
        assertTrue(fine.toString(), fine.isEmpty());
    }
}
