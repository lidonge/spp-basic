package com.servpp.service.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.Test;

/** A DateTime inside stored facts is kept as its canonical text and read back strictly. */
public class ParticipantSnapshotInstantTest {
    public static class Leg {
        public String code;
        public Instant dep;
        public Leg() { }
        Leg(String code, Instant dep) { this.code = code; this.dep = dep; }
    }

    @Test public void anInstantInsideAStoredArrayIsCanonicalText() {
        String json = ParticipantSnapshotJson.encode(List.of(new Leg("a", Instant.ofEpochMilli(1796893200500L)),
                new Leg("b", Instant.ofEpochMilli(-62135596800000L))));
        assertEquals("[{\"code\":\"a\",\"dep\":\"2026-12-10T09:00:00.500Z\"},{\"code\":\"b\",\"dep\":\"0001-01-01T00:00:00.000Z\"}]", json);
        assertEquals("[\"2026-12-10T09:00:00.500Z\"]", ParticipantSnapshotJson.encode(List.of(Instant.ofEpochMilli(1796893200500L))));
    }

    /** The mapper that hydrate reads stored facts with (private: the test reaches it by reflection). */
    private static com.fasterxml.jackson.databind.ObjectMapper storedFacts() throws Exception {
        var field = ParticipantSnapshotJson.class.getDeclaredField("MAPPER");
        field.setAccessible(true);
        return (com.fasterxml.jackson.databind.ObjectMapper) field.get(null);
    }

    @Test public void storedTextIsReadBackAndANumberIsRefused() throws Exception {
        var mapper = storedFacts();
        List<Leg> legs = mapper.readValue("[{\"code\":\"a\",\"dep\":\"2026-12-10T09:00:00.500Z\"}]",
                new com.fasterxml.jackson.core.type.TypeReference<List<Leg>>() { });
        assertEquals(Instant.ofEpochMilli(1796893200500L), legs.get(0).dep);
        List<Instant> marks = mapper.readValue("[\"2026-12-10T09:00:00Z\"]", new com.fasterxml.jackson.core.type.TypeReference<List<Instant>>() { });
        assertEquals(Instant.ofEpochMilli(1796893200000L), marks.get(0));
        assertTrue(ParticipantSnapshotJson.matches(marks, "[\"2026-12-10T09:00:00.000Z\"]"));
        try {
            mapper.readValue("[{\"code\":\"a\",\"dep\":1796893200.500000000}]", new com.fasterxml.jackson.core.type.TypeReference<List<Leg>>() { });
            throw new AssertionError("a number is not a stored DateTime");
        } catch (java.io.IOException refused) {
            assertTrue(String.valueOf(com.servpp.service.runtime.SppDateTimeJson.rejection(refused)), com.servpp.service.runtime.SppDateTimeJson.rejection(refused) != null);
        }
    }
}
