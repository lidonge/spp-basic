package com.servpp.service.technical;

import java.util.Set;

/** Retain the application repository and its transaction, bypassing both invocation and shared row caches. */
public final class PrimaryRead implements TechnicalService {
    @Override public Set<Capability> capabilities() { return Set.of(Capability.SELECT_READ_SOURCE); }
    @Override public void handle(TechnicalInvocation event) { event.call().useReadSource(ReadSource.primary()); }
}
