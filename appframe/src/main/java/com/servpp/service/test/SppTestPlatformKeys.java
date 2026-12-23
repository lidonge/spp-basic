package com.servpp.service.test;

import com.servpp.service.repository.TableOps;
import java.util.HashSet;
import java.util.Set;

/**
 * The test keys of one unit test: a quantum participant whose APP table has a technical (platform) primary key gets a
 * key from here, so a test names only business facts. The sequence starts at 1 in every test (one instance per test),
 * numeric columns get the number, text columns {@code T<number>} (the number alone when the column is too short for
 * that); a value some participant already holds is skipped, so two participants never share a key.
 * <p>
 * The only implementation of this rule: the native runner uses it while it runs a unit test, the Spring and TypeScript
 * test emitters of the CLI use it while they write the same test, so one {@code .spptest} names the same keys on every
 * target.
 */
public final class SppTestPlatformKeys {
    private final Set<String> taken = new HashSet<>();
    private long sequence;

    /** A key a participant already holds (it is kept, and the sequence skips it). */
    public void taken(String key) {
        if (key != null) taken.add(key);
    }

    /** The next free key for the column, or null when the column cannot hold even the bare number. */
    public String next(TableOps.PlatformKey column) {
        while (true) {
            long number = ++sequence;
            String key = column.numeric() ? Long.toString(number) : "T" + number;
            if (key.length() > column.length()) key = Long.toString(number);
            if (key.length() > column.length()) return null;
            if (taken.add(key)) return key;
        }
    }
}
