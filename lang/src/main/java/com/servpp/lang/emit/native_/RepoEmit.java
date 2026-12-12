package com.servpp.lang.emit.native_;

/**
 * NGR seam (docs/ngr/extension-points.md). S3: repository/persistence/snapshot emission (typed DAO calls, hydration, copy/restore).
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class RepoEmit {
    private RepoEmit() { }

    /** The generated class of the stored form of an APP table (generator and runtime agree on this name). */
    public static String tableClassName(String businessType) { return businessType + "Table"; }
}
