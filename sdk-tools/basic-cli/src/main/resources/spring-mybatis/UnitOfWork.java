import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Participant state shared by the rules and stores in one scenario invocation. */
public final class UnitOfWork {
    private final boolean trackRevisions;
    private Set<Object> identified;
    private IdentityHashMap<Object, Object> revisions;
    private IdentityHashMap<Object, Map<Class<?>, Object>> views;

    public UnitOfWork() {
        this(true);
    }

    private UnitOfWork(boolean trackRevisions) {
        this.trackRevisions = trackRevisions;
    }

    public static UnitOfWork withoutRevisions() {
        return new UnitOfWork(false);
    }

    public Set<Object> identities() {
        if (identified == null) identified = Collections.newSetFromMap(new IdentityHashMap<>());
        return identified;
    }

    public boolean isIdentified(Object participant) {
        return identified != null && identified.contains(participant);
    }

    public void identify(Object participant) {
        identities().add(participant);
    }

    public void forgetIdentity(Object participant) {
        if (identified != null) identified.remove(participant);
    }

    public void copyIdentification(Object source, Object target) {
        if (isIdentified(source)) identify(target);
        else forgetIdentity(target);
    }

    public boolean tracksRevisions() {
        return trackRevisions;
    }

    public void remember(Object participant, Object revision) {
        if (!trackRevisions) return;
        revisions().put(participant, revision);
    }

    public Object baseline(Object participant) {
        return revisions == null ? null : revisions.get(participant);
    }

    public void forgetBaseline(Object participant) {
        if (revisions != null) revisions.remove(participant);
    }

    public <T> T view(Object participant, Class<T> type, Supplier<T> factory) {
        return SppParticipants.view(views(), participant, type, factory);
    }

    public Runnable checkpoint(Object... participants) {
        return SppParticipants.checkpoint(identities(), revisions(), views(), participants);
    }

    private IdentityHashMap<Object, Object> revisions() {
        if (revisions == null) revisions = new IdentityHashMap<>();
        return revisions;
    }

    private IdentityHashMap<Object, Map<Class<?>, Object>> views() {
        if (views == null) views = new IdentityHashMap<>();
        return views;
    }
}
