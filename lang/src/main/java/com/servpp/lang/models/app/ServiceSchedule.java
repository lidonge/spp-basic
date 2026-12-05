package com.servpp.lang.models.app;

import java.util.List;

/** An APP schedule runs after one of the listed services, or continuously if none are listed. */
public record ServiceSchedule(String service, List<String> triggers) {
    public ServiceSchedule {
        triggers = List.copyOf(triggers);
    }

    public boolean continuous() {
        return triggers.isEmpty();
    }
}
