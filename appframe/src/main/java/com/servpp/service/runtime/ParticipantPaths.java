package com.servpp.service.runtime;

/** The checked link of a participant path: the value itself, or the PARTICIPANT_MISSING rejection when it is empty. */
public final class ParticipantPaths {
    private ParticipantPaths() { }

    public static <T> T required(T link) {
        if (link == null) throw missing();
        return link;
    }

    private static ParticipantRejection missing() { return new ParticipantRejection(); }
}
