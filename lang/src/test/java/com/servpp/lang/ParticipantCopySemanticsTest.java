package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

public class ParticipantCopySemanticsTest {
    private java.util.List<String> validate(String body) throws Exception {
        var source=Files.createTempFile("participant-copy", ".spp");
        try {
            Files.writeString(source,"domain rules; Role Item { long amount; } Role Other { long amount; } Role Batch { Item item; Item[] items; Other secondary; } atomic calculate freeze(Batch a, Batch b, Item[] items) { "+body+" }");
            SppProject p=new SppProject();new SppCompiler(source.toFile(),p).compile();
            return p.getSppDomainMap().get("rules").validateBusinessCalculations();
        } finally { Files.deleteIfExists(source); }
    }
    @Test public void copiesKeepObjectTypesAndCollectionDimensions() throws Exception {
        assertTrue(validate("b.item = a.item.copy; b.items = items.copy; b.secondary = (null).copy;").isEmpty());
        assertFalse(validate("b.item = a.secondary.copy;").isEmpty());
        assertFalse(validate("b.item = items.copy;").isEmpty());
        assertFalse(validate("b.items = a.item.copy;").isEmpty());
    }
    @Test public void copyFunctionFormIsLegacySyntax() throws Exception {
        var failure = assertThrows(java.io.IOException.class, () -> validate("b.item = copy(a.item);"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("SPP legacy syntax"));
    }
    @Test public void numbersAreNotParticipantSnapshots() throws Exception {
        assertFalse(validate("b.item.amount = a.item.amount.copy;").isEmpty());
        assertFalse(validate("b.item = copy(a.item, b.item);").isEmpty());
        assertThrows(java.io.IOException.class, () -> validate("b.item = ().copy;"));
    }
}
