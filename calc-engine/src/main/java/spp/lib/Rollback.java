package spp.lib;

/** An open change journal of a collection. {@code finish(false)} restores the state at the checkpoint. */
public interface Rollback {
    void finish(boolean commit);
}
