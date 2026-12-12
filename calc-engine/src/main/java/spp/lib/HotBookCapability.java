package spp.lib;

/**
 * Capability markers that tell the compiler a bound collection class can be stored as the hosted static book (A-402).
 * The compiler never compares class names: any class on its classpath that implements the marker, including a
 * third-party one, gets the same generated hot-book path. The class stays responsible for its own parameters
 * (opaque to the compiler apart from the ones named below) and for behaving like {@link SppCollection}.
 */
public interface HotBookCapability {
    /**
     * A collection of levels addressed by a price grid. Contract: the bound class accepts the parameters {@code step}
     * (grid distance, default 1), {@code low} (first grid key, default 0) and {@code slots} (grid size, default 1024);
     * the generator reads them as the book geometry. Elements of the ladder each hold a {@link Queue} collection.
     */
    interface Ladder extends HotBookCapability { }

    /**
     * A first-in-first-out queue per level whose order key only grows. Contract: the bound class accepts {@code capacity}
     * (initial slots per level) and optional {@code layoutXxx} hints for the hosted record layout.
     */
    interface Queue extends HotBookCapability { }
}
