package com.servpp.lang;
import java.nio.file.Files;
import com.servpp.lang.models.SppProject;
import org.junit.Test;
import static org.junit.Assert.*;
public class ParticipantAppendTest {
    private java.util.List<String> validate(String body) throws Exception {
        var spp = Files.createTempFile("participant-append", ".spp");
        Files.writeString(spp, "domain sample; Role Item { int value; } Role Other { int value; } Contract Batch { Item[] items; Item item; Other secondary; } atomic calculate build(Batch batch, Item[] items) { " + body + " }");
        var project = new SppProject(); new SppCompiler(spp.toFile(), project).compile();
        return project.getDomain("sample").validateBusinessCalculations();
    }
    @Test public void appendChecksElementTypeAndCollectionDimension() throws Exception {
        assertTrue(validate("batch.items += batch.item;").isEmpty());
        assertFalse(validate("batch.items += batch.secondary;").isEmpty());
        assertFalse(validate("batch.item += batch.item;").isEmpty());
        assertFalse(validate("batch.items += batch.items;").isEmpty());
        assertTrue(validate("Item[] local = items; local += batch.item; batch.items = local;").isEmpty());
    }
    @Test public void appendFunctionFormIsLegacySyntax() throws Exception {
        for (String body : java.util.List.of("batch.items = append(batch.items, batch.item);",
                "Item[] local = append(items, batch.item);")) {
            var failure = assertThrows(java.io.IOException.class, () -> validate(body));
            assertTrue(failure.getMessage(), failure.getMessage().contains("SPP legacy syntax"));
        }
    }
}
