package com.servpp.lang.emit.native_;

/**
 * NGR seam (docs/ngr/extension-points.md). S1: quantum update emission (plan constants, value locks, bounds, journal rows, conservation checks).
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class QuantumEmit {
    private QuantumEmit() { }
}
