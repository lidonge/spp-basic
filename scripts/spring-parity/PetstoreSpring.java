package com.servpp.petdemo;

import java.util.function.Supplier;

final class PetstoreSpring {
    private static final ThreadLocal<Call> CALL = new ThreadLocal<>();
    private static final ThreadLocal<com.fasterxml.jackson.databind.JsonNode> REPLY = new ThreadLocal<>();

    enum Origin { USER }
    record Call(String serial) { }

    static boolean isAvailable() {
        return true;
    }

    static boolean wasReplay() {
        return REPLY.get() != null && REPLY.get().path("replayed").asBoolean();
    }

    static void recordReply(com.fasterxml.jackson.databind.JsonNode reply) {
        if (reply == null) REPLY.remove();
        else REPLY.set(reply);
    }

    static com.fasterxml.jackson.databind.JsonNode reply() {
        return REPLY.get();
    }

    static Call call() {
        return CALL.get();
    }

    static <T> T remote(Origin origin, String caller, String serial, Supplier<T> action) {
        var previous = CALL.get();
        CALL.set(new Call(serial));
        try {
            return action.get();
        } finally {
            if (previous == null) CALL.remove();
            else CALL.set(previous);
        }
    }
}
