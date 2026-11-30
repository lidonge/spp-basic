package com.servpp.service.transaction.dtm;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Barrier store for one process and for tests; it does not survive a restart. */
public final class InMemoryDtmBranchStore implements DtmBranchStore {
    private final Map<String, String> states = new ConcurrentHashMap<>();
    private final Map<String, String> evidence = new ConcurrentHashMap<>();

    private static String key(String gid, String branch, String op) { return gid + '\u0001' + branch + '\u0001' + op; }

    public String begin(String gid, String branch, String op, String state) {
        return states.putIfAbsent(key(gid, branch, op), state);
    }
    public void set(String gid, String branch, String op, String state) { states.put(key(gid, branch, op), state); }
    public Optional<String> state(String gid, String branch, String op) { return Optional.ofNullable(states.get(key(gid, branch, op))); }
    public boolean any(String gid, String state) {
        String prefix = gid + '\u0001';
        return states.entrySet().stream().anyMatch(entry -> entry.getKey().startsWith(prefix) && entry.getValue().equals(state));
    }
    public void putEvidence(String gid, String branch, String value) { evidence.put(gid + '\u0001' + branch, value); }
    public Optional<String> evidence(String gid, String branch) { return Optional.ofNullable(evidence.get(gid + '\u0001' + branch)); }
}
