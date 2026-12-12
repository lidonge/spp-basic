package com.servpp.lang.emit.native_;

/**
 * NGR seam (docs/ngr/extension-points.md). S7: per-application wiring (App Application class), schema, HTTP routes; replaces the properties catalog.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class AppWiringEmit {
    private AppWiringEmit() { }
}
