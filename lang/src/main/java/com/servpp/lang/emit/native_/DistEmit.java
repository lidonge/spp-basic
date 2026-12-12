package com.servpp.lang.emit.native_;

/**
 * NGR seam (docs/ngr/extension-points.md). S6: saga, compensation, remote compensation, TCC, remote/backend emission.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class DistEmit {
    private DistEmit() { }
}
