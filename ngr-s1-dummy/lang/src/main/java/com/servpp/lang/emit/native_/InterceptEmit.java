package com.servpp.lang.emit.native_;

/**
 * NGR seam (docs/ngr/extension-points.md). S5: b*p interception (bound technical services), trace, idempotency, scope metadata, response headers.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class InterceptEmit {
    private InterceptEmit() { }
}
