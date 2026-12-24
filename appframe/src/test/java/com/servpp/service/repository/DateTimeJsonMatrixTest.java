package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.servpp.service.runtime.LocalResources;
import com.servpp.service.runtime.SppDateTimeJson;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DateTimeJsonMatrixTest {
    private static final List<Instant> TIMES = Arrays.asList(Instant.parse("2026-12-10T09:00:00.125Z"),
            Instant.parse("2026-12-10T09:00:00Z"), Instant.parse("1969-12-31T23:59:58.875Z"), null);
    private static final String TEXT = """
            ["2026-12-10T09:00:00.125Z","2026-12-10T09:00:00.000Z","1969-12-31T23:59:58.875Z",null]""";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    public record Facts(@JsonDeserialize(contentUsing = SppDateTimeJson.Reader.class) List<Instant> times, LocalDate day) { }
    private TimeZone previous;

    @Before public void inNonUtcZone() {
        previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));
    }

    @After public void restoreZone() {
        TimeZone.setDefault(previous);
    }

    @Test public void M15_M21_localResourcesPersistsCanonicalSnapshotFacts() throws Exception {
        var source = source();
        var resources = LocalResources.forLocalTests(source, new ObjectMapper().findAndRegisterModules());
        resources.snapshots(source, "MATRIX_SNAPSHOTS");
        var repository = resources.getGeneratedServiceRuntime().getObjectRepository();
        var facts = new Facts(TIMES, DAY);

        repository.save("Facts", "new", facts);
        var stored = new ObjectMapper().readTree(repository.find("Facts", "new").orElseThrow().payloadJson());
        assertEquals(TEXT, stored.path("times").toString());
        assertEquals("2026-12-10", stored.path("day").textValue());
        assertEquals(facts, repository.require("Facts", "new", Facts.class));
    }

    @Test public void M15_M21_readsOldSnapshotTextAndDefaultJacksonFormats() throws Exception {
        var source = source();
        var jackson = new ObjectMapper().findAndRegisterModules();
        var facts = new Facts(TIMES, DAY);
        var oldRuntime = LocalResources.forLocalTests(source, jackson);
        // The initial snapshot store used the caller's default mapper before a PHY repository was installed.
        oldRuntime.getGeneratedServiceRuntime().getObjectRepository().save("Facts", "numeric", facts);
        var freshRuntime = LocalResources.forLocalTests(source, jackson);
        assertEquals(facts, freshRuntime.getGeneratedServiceRuntime().getObjectRepository()
                .require("Facts", "numeric", Facts.class));

        var oldText = jackson.copy().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var legacy = new JdbcObjectSnapshotStore(source, ignored -> {
            try {
                return oldText.writeValueAsString(facts);
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }, "MATRIX_SNAPSHOTS");
        legacy.save("Facts", "old-text", facts);
        freshRuntime.snapshots(source, "MATRIX_SNAPSHOTS");
        var repository = freshRuntime.getGeneratedServiceRuntime().getObjectRepository();
        assertTrue(repository.find("Facts", "old-text").orElseThrow().payloadJson().contains("2026-12-10T09:00:00Z"));
        assertEquals(facts, repository.require("Facts", "old-text", Facts.class));
    }

    @Test public void M17_unchangedDateTimeBaselineSurvivesASelectedPatch() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules().registerModule(SppDateTimeJson.module());
        var prior = "{\"version\":1,\"times\":" + TEXT + "}";
        assertTrue(ParticipantSnapshotJson.matches(TIMES, TEXT));
        assertFalse(ParticipantSnapshotJson.matches(TIMES, TEXT.replace(".125Z", ".126Z")));
        var snapshot = new ObjectSnapshot("Facts", "same", prior, null);
        var patch = ParticipantUpdatePatch.create(Map.of("version", 2, "times", TIMES), snapshot, Set.of("version"), mapper);
        var stored = mapper.valueToTree(patch.facts());
        assertEquals(Set.of("version"), patch.paths());
        assertEquals(2, stored.path("version").intValue());
        assertTrue(ParticipantSnapshotJson.matches(TIMES, stored.path("times").toString()));
    }

    private static JdbcDataSource source() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return source;
    }
}
