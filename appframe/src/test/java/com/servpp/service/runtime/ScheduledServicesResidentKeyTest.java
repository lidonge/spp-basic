package com.servpp.service.runtime;

import static org.junit.Assert.*;

import org.junit.Test;

/** Group key rule: a group value is bound under a key; a null key is refused when bound, a missing one is reported on lookup. */
public class ScheduledServicesResidentKeyTest {
    @Test public void bindRefusesANullKey() {
        try (var scope = ScheduledServices.open()) {
            var refused = assertThrows(IllegalArgumentException.class,
                    () -> scope.bind("dom", "Book", String.class, null, "value"));
            assertTrue(refused.getMessage(), refused.getMessage().contains("dom.Book.String"));
        }
    }

    @Test public void residentWithKeyFindsTheBoundValue() {
        try (var scope = ScheduledServices.open()) {
            scope.bind("dom", "Book", String.class, "k", "value");
            assertEquals("value", ScheduledServices.resident("dom", "Book", String.class, "k"));
        }
    }

    @Test public void residentWithoutAKeyIsMissingNotTheSoleValue() {
        try (var scope = ScheduledServices.open()) {
            scope.bind("dom", "Book", String.class, "k", "value");
            var missing = assertThrows(IllegalStateException.class,
                    () -> ScheduledServices.resident("dom", "Book", String.class, null));
            assertTrue(missing.getMessage(), missing.getMessage().startsWith("SCHEDULE_GROUP_VALUE_MISSING: dom.Book.String"));
            assertThrows(IllegalStateException.class, () -> ScheduledServices.resident("dom", "Book", String.class, "other"));
        }
    }
}
