package com.servpp.service.ngr;

/**
 * NGR S1: a straight quantum provider runs another body (a functional-test fake standing in for its own body) inside
 * its quantum envelope: positions, locks, bookings and conservation are the provider's, emitted by the generator.
 */
public interface QuantumEnvelope {
    void $quantum(Object[] arguments, Runnable body);
}
