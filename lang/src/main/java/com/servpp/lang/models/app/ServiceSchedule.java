package com.servpp.lang.models.app;

import java.util.List;

/** An APP schedule runs after one of the listed services, or continuously if none are listed. */
public record ServiceSchedule(String service, List<String> triggers, List<String> participants) {
    public ServiceSchedule {
        triggers = List.copyOf(triggers);
        if (participants != null) participants = List.copyOf(participants);
    }

    public ServiceSchedule(String service, List<String> triggers) {
        this(service, triggers, null);
    }

    public boolean continuous() {
        return triggers.isEmpty();
    }
}
