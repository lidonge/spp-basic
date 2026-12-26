package com.servpp.service.repository;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import com.servpp.service.runtime.ParticipantCopies;
import com.servpp.service.runtime.RoleArgumentAliases;

/** Physical query baselines, keyed by the stable participant instance. */
public final class RepositoryParticipantSnapshots {
    private static final ThreadLocal<Map<Object, Object>> CURRENT = ThreadLocal.withInitial(
            () -> Collections.synchronizedMap(new IdentityHashMap<>()));
    private RepositoryParticipantSnapshots() { }

    /** Whether the current invocation has any repository or storage identity evidence. */
    public static boolean hasMetadata() { return !CURRENT.get().isEmpty(); }

    /**
     * Whether the participant carries a real storage baseline: a revision with a token, which only a repository read or
     * insert gives. A skipped insert (the row already existed) and a transient identity (a find that missed) have no token
     * and are not stored.
     */
    static boolean isStored(Object participant) {
        return participant != null && CURRENT.get().get(participant) instanceof Baseline data
                && data.revisions().values().stream().anyMatch(revision -> revision.token() != null);
    }

    /**
     * Whether the participant carries a token-bearing storage baseline of the row {@code objectId} of {@code objectType}:
     * read or inserted as that row. A role projected from a stored row of another type carries that type's revision and
     * is not stored as this one.
     */
    static boolean isStoredAs(Object participant, String objectType, String objectId) {
        return participant != null && CURRENT.get().get(participant) instanceof Baseline data
                && data.revisions().values().stream().anyMatch(revision -> revision.token() != null
                        && revision.objectType().equals(objectType) && java.util.Objects.equals(revision.objectId(), objectId));
    }

    private static void put(Object participant, Object baseline) {
        CURRENT.get().put(participant, baseline);
        sync(participant);
    }

    private static void remove(Object participant) {
        CURRENT.get().remove(participant);
        sync(participant);
    }

    /** Keeps the typed identity of a generated model equal to {@link #objectIdentity} of its own type. */
    private static void sync(Object participant) {
        if (participant instanceof StorageIdentified model) model.sppStorageIdentity(ownIdentity(participant, CURRENT.get().get(participant)));
    }

    private static String ownIdentity(Object participant, Object baseline) {
        if (!(baseline instanceof Baseline data)) return null;
        String type = participant.getClass().getSimpleName(), found = null;
        for (Revision revision : data.revisions().values()) {
            if (!revision.objectType().equals(type)) continue;
            if (found != null && !found.equals(revision.objectId())) return StorageIdentified.AMBIGUOUS;
            found = revision.objectId();
        }
        return found;
    }

    private static void syncAll(java.util.Collection<Object> participants) {
        for (Object participant : participants) sync(participant);
    }

    private record Baseline(Object facts,Map<String,Object> platform, Map<String,Revision> revisions) { }
    private record SkippedInsert(ObjectRepository repository, String type, String id) { }
    private record SkippedInserts(Set<SkippedInsert> rows) { }

    /** A duplicate can invalidate a plan for a fresh participant without providing that participant a read baseline. */
    static void skippedInsert(Object participant, ObjectRepository repository, String type, String id) {
        var baselines = CURRENT.get();
        synchronized (baselines) {
            Object previous = baselines.get(participant);
            if (previous != null && !(previous instanceof SkippedInserts)) return;
            var rows = new java.util.HashSet<SkippedInsert>();
            if (previous instanceof SkippedInserts skipped) rows.addAll(skipped.rows());
            rows.add(new SkippedInsert(repository, type, id));
            baselines.put(participant, new SkippedInserts(Set.copyOf(rows)));
        }
    }
    public record Revision(ObjectRepository repository, String objectType, String objectId, String token, String origin) {
        public Revision(ObjectRepository repository, String objectType, String objectId, String token) {
            this(repository, objectType, objectId, token, null);
        }
    }
    public record WireRevision(String origin, String objectType, String objectId, String token) { }
    public record PrivateIdentity(String type, String id) { }
    /** Only identities confirmed by local APP independent storage; never copy email/phone business keys. */
    public static java.util.List<PrivateIdentity> privateIdentities(Object participant) {
        Object baseline=CURRENT.get().get(participant);
        if(!(baseline instanceof Baseline data))return java.util.List.of();
        return data.revisions().values().stream()
                .filter(revision->revision.repository() instanceof JdbcObjectRepository jdbc && jdbc.hasIndependentIdentity(revision.objectType()))
                .map(revision->new PrivateIdentity(revision.objectType(),revision.objectId())).distinct().toList();
    }
    public record WireBaseline(@com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = ExactBaselineFactsDeserializer.class) Object facts, Map<String,Object> platform, java.util.List<WireRevision> revisions) { }
    public static WireBaseline exportBaseline(Object participant, String origin) {
        Object value = CURRENT.get().get(participant);
        if (!(value instanceof Baseline data)) return null;
        return new WireBaseline(data.facts(), data.platform(), data.revisions().values().stream()
                .map(revision -> new WireRevision(revision.origin() == null ? origin : revision.origin(),
                        revision.objectType(), revision.objectId(), revision.token())).toList());
    }
    public static void importBaseline(Object participant, WireBaseline wire, Object facts) {
        if (wire == null) return;
        Map<String,Revision> revisions = new java.util.HashMap<>();
        for (WireRevision revision : wire.revisions()) revisions.put(revision.objectType() + ":" + revision.objectId(),
                new Revision(null, revision.objectType(), revision.objectId(), revision.token(), revision.origin()));
        put(participant, new Baseline(facts, Map.copyOf(wire.platform()), Map.copyOf(revisions)));
    }
    public static void loaded(Object participant, ObjectRepository repository, ObjectSnapshot snapshot) {
        loaded(participant, repository, snapshot, Map.of());
    }
    static void loaded(Object participant, ObjectRepository repository, ObjectSnapshot snapshot, Map<String,Object> platform) {
        InsertRaceRetry.loaded(repository, snapshot);
        rememberLoaded(participant, repository, snapshot, platform);
    }

    private static void rememberLoaded(Object participant, ObjectRepository repository, ObjectSnapshot snapshot,
                                       Map<String, Object> platform) {
        put(participant, new Baseline(ParticipantCopies.copy(participant), Map.copyOf(platform),
                mergeRevisions(participant, new Revision(repository, snapshot.objectType(), snapshot.objectId(), snapshot.revision()))));
    }
    public static void transfer(Object source, Object target) {
        transfer(source, target, facts -> source.getClass() == target.getClass() ? facts : ParticipantCopies.copy(target));
    }

    public static void transfer(Object source, Object target, java.util.function.UnaryOperator<Object> projectFacts) {
        Object baseline = CURRENT.get().get(source);
        if (baseline instanceof SkippedInserts skipped) {
            for (var row : skipped.rows()) skippedInsert(target, row.repository(), row.type(), row.id());
        }
        if (baseline instanceof Baseline data) {
            Map<String,Revision> revisions = new java.util.HashMap<>();
            Object current = CURRENT.get().get(target);
            Map<String,Object> platform = data.platform();
            if (current instanceof Baseline previous) {
                revisions.putAll(previous.revisions());
                for(var incoming:data.revisions().values())if(incoming.token()!=null)
                    revisions.entrySet().removeIf(entry->entry.getValue().objectType().equals(incoming.objectType())
                            && entry.getValue().repository()==null && entry.getValue().token()==null);
                // Root entity facts do not replace the role table's technical identity.
                if (!source.getClass().getSimpleName().equals(target.getClass().getSimpleName())) platform = previous.platform();
            }
            revisions.putAll(data.revisions());
            put(target, new Baseline(data.facts() == null ? null : projectFacts.apply(data.facts()), platform, Map.copyOf(revisions)));
        }
    }

    /** Initial hydration can establish a baseline. Write-back through a view keeps an established baseline. */
    public static void adoptRoleRead(Object source, Object target, java.util.function.UnaryOperator<Object> projectFacts) {
        var baselines = CURRENT.get();
        synchronized (baselines) {
            Object baseline = baselines.get(target);
            if (baseline == null || baseline instanceof SkippedInserts) transfer(source, target, projectFacts);
        }
    }
    public static String requireRevision(Object participant, ObjectRepository repository, String type, String id) {
        Object baseline = CURRENT.get().get(participant);
        if (!(baseline instanceof Baseline data)) throw new IllegalStateException("PERSISTENCE_READ_REVISION_REQUIRED");
        Revision revision = data.revisions().get(type + ":" + id);
        if (revision == null || revision.token() == null) throw new IllegalStateException("PERSISTENCE_READ_REVISION_REQUIRED");
        boolean importedHere = revision.repository() == null && com.servpp.service.runtime.DomainRpcContext.currentDomain() != null
                && java.util.Objects.equals(revision.origin(), com.servpp.service.runtime.DomainRpcContext.currentDomain());
        if ((!importedHere && revision.repository() != repository) || !revision.objectType().equals(type) || !revision.objectId().equals(id))
            throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_CHANGED");
        return revision.token();
    }
    public static void advanced(Object participant, ObjectRepository repository, String type, String id, String token) {
        put(participant, new Baseline(ParticipantCopies.copy(participant), Map.of(),
                mergeRevisions(participant, new Revision(repository, type, id, token))));
    }

    /** A generated update advances the revision of the same row on its caller's role views. */
    public static void carryRoleWriteRevision(Object written, Object argument, String type, String id) {
        Object caller = RoleArgumentAliases.caller(argument);
        if (caller == null || !(CURRENT.get().get(written) instanceof Baseline source)) return;
        String key = type + ":" + id;
        Revision revision = source.revisions().get(key);
        if (revision == null || revision.token() == null) return;
        for (; caller != null; caller = RoleArgumentAliases.caller(caller)) {
            if (!(CURRENT.get().get(caller) instanceof Baseline target)) continue;
            Revision previous = target.revisions().get(key);
            if (previous == null || previous.repository() != revision.repository() || previous.equals(revision)) continue;
            put(caller, new Baseline(target.facts(), target.platform(), mergeRevisions(caller, revision)));
        }
    }
    private static Map<String,Revision> mergeRevisions(Object participant, Revision revision) {
        Map<String,Revision> result = new java.util.HashMap<>();
        Object previous = CURRENT.get().get(participant);
        if (previous instanceof Baseline data) result.putAll(data.revisions());
        result.put(revision.objectType() + ":" + revision.objectId(), revision);
        return Map.copyOf(result);
    }
    /** The baseline an insert has just made, so the {@code remember} that follows it in the generated write can reuse its facts. */
    private static final ThreadLocal<Object[]> INSERTED = new ThreadLocal<>();
    /** {@link #loaded} for the row an insert has just written: its facts are the participant's own, as {@code remember} would copy them. */
    public static void loadedByInsert(Object participant, ObjectRepository repository, ObjectSnapshot snapshot) {
        rememberLoaded(participant, repository, snapshot, Map.of());
        INSERTED.set(new Object[] { participant, CURRENT.get().get(participant) });
    }
    public static void remember(Object participant,ObjectRepository repository,String objectType,String objectId) {
        Object[] inserted = INSERTED.get();
        if (inserted != null) {
            INSERTED.remove();
            // Same participant, baseline untouched since the insert wrote it: the copy it holds is the copy remember would make.
            if (inserted[0] == participant && participant != null && inserted[1] instanceof Baseline data && CURRENT.get().get(participant) == data) {
                put(participant,new Baseline(data.facts(),repository.platformFacts(objectType,objectId),data.revisions()));
                return;
            }
        }
        if(participant!=null) put(participant,new Baseline(ParticipantCopies.copy(participant),repository.platformFacts(objectType,objectId),
                CURRENT.get().get(participant) instanceof Baseline data ? data.revisions() : Map.of()));
    }
    public static Map<String, Object> platformFacts(Object participant) {
        Object baseline = CURRENT.get().get(participant);
        return baseline instanceof Baseline data ? data.platform() : Map.of();
    }
    /** A loaded participant keeps the storage identity established by its owning repository. */
    public static java.util.Optional<String> objectIdentity(Object participant, String objectType) {
        Object baseline = CURRENT.get().get(participant);
        if (!(baseline instanceof Baseline data)) return java.util.Optional.empty();
        var identities = data.revisions().values().stream()
                .filter(revision -> revision.objectType().equals(objectType))
                .map(Revision::objectId).distinct().toList();
        if (identities.size() > 1) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_AMBIGUOUS");
        return identities.stream().findFirst();
    }
    /** A fresh independent participant has one provisional ID before facts are copied into related participants. */
    public static void prepareTransientIdentity(Object participant,String type) {
        synchronized(CURRENT.get()) {
            Object previous=CURRENT.get().get(participant);
            if(previous instanceof Baseline data) {
                var own=data.revisions().values().stream().filter(revision->revision.objectType().equals(type)).toList();
                if(own.size()==1 && own.get(0).repository()==null && own.get(0).token()==null)return;
                var retained=new java.util.HashMap<>(data.revisions());retained.entrySet().removeIf(entry->entry.getValue().objectType().equals(type));
                put(participant,new Baseline(ParticipantCopies.copy(participant),Map.of(),Map.copyOf(retained)));
            }
            attachIdentity(participant,type,java.util.UUID.randomUUID().toString());
        }
    }

    public static String identityOrCreate(Object participant, String type) {
        synchronized (CURRENT.get()) {
            var existing = objectIdentity(participant,type);
            if (existing.isPresent()) return existing.get();
            String identity = java.util.UUID.randomUUID().toString();
            attachIdentity(participant,type,identity);
            return identity;
        }
    }
    public static void attachIdentity(Object participant, String type, String identity) {
        Object previous = CURRENT.get().get(participant);
        Baseline baseline = previous instanceof Baseline data ? data : new Baseline(null,Map.of(),Map.of());
        put(participant,new Baseline(baseline.facts(),baseline.platform(),
                mergeRevisions(participant,new Revision(null,type,identity,null))));
    }
    /** Explicit source-language assignment replaces the old value, including its private identity. */
    public static void replaceMetadata(Object source, Object target) {
        Object baseline = CURRENT.get().get(source);
        if (baseline == null) remove(target);
        else put(target, baseline);
    }
    public static void copyMetadata(Object source, Object target) {
        Object baseline = CURRENT.get().get(source);
        if (baseline instanceof SkippedInserts skipped) {
            for (var row : skipped.rows()) skippedInsert(target, row.repository(), row.type(), row.id());
        } else if (baseline != null) put(target,baseline);
    }
    public static Object platform(Object participant,String column) {
        Object baseline=CURRENT.get().get(participant);
        if (!(baseline instanceof Baseline data) || !data.platform().containsKey(column))
            throw new IllegalStateException("PERSISTENCE_PLATFORM_QUERY_SNAPSHOT_REQUIRED");
        return data.platform().get(column);
    }
    public static void remember(Object participant) {
        if (participant != null) {
            Object existing = CURRENT.get().get(participant);
            put(participant, existing instanceof Baseline data
                    ? new Baseline(ParticipantCopies.copy(participant), data.platform(), data.revisions())
                    : ParticipantCopies.copy(participant));
        }
    }

    public static Object require(Object participant) {
        return requireFacts(CURRENT.get().get(participant));
    }

    /** A same-key insert collision is retriable. The generated key accessor is needed only on this path. */
    public static Object requireForWrite(Object participant, ObjectRepository repository, String type, Supplier<String> id) {
        Object baseline = CURRENT.get().get(participant);
        if (baseline instanceof SkippedInserts skipped && repository instanceof JdbcObjectRepository jdbc) {
            String key = id.get();
            for (var row : skipped.rows()) {
                if (row.type().equals(type) && row.id().equals(key) && jdbc.confirmSkippedInsert(row.repository(), type, key))
                    throw new InsertRaceRetry.Conflict(row.repository(), type, key);
            }
        }
        return requireFacts(baseline);
    }

    private static Object requireFacts(Object baseline) {
        if (baseline == null || baseline instanceof SkippedInserts) throw new IllegalStateException("PERSISTENCE_QUERY_SNAPSHOT_REQUIRED");
        return baseline instanceof Baseline data ? data.facts() : baseline;
    }

    public static Map<Object, Object> checkpoint() {
        var current = CURRENT.get();
        synchronized (current) { return new IdentityHashMap<>(current); }
    }

    /** A write image identifies a repository row even when the write used a connection-bound view. */
    public record Row(ObjectRepository repository, String type, String id) {
        public Row {
            if (repository instanceof JdbcObjectRepository jdbc) repository = jdbc.root();
        }
    }

    /**
     * Only compensated rows regain their old revisions. Include aliases carrying the same revision and participants
     * first loaded in the stage. A role can carry several rows, including one advanced by an independent call.
     */
    public static void restoreRows(Map<Object, Object> before, Set<Row> rows, Set<Object> written) {
        if (rows.isEmpty()) return;
        var current = CURRENT.get();
        synchronized (current) {
            var participants = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            participants.addAll(before.keySet());
            participants.addAll(current.keySet());
            for (Object participant : participants) {
                Object prior = before.get(participant), live = current.get(participant);
                if (prior == live) continue;
                var old = revisions(prior);
                var retained = new java.util.HashMap<>(revisions(live));
                boolean affected = written.contains(participant);
                for (Revision revision : revisions(live).values()) {
                    if (matches(rows, revision)) {
                        retained.remove(revision.objectType() + ":" + revision.objectId());
                        affected = true;
                    }
                }
                for (var entry : old.entrySet()) {
                    if (matches(rows, entry.getValue())) {
                        retained.putIfAbsent(entry.getKey(), entry.getValue());
                        affected = true;
                    }
                }
                if (affected) restoreParticipant(participant, prior, live, retained);
            }
        }
    }

    private static boolean matches(Set<Row> rows, Revision revision) {
        return rows.contains(new Row(revision.repository(), revision.objectType(), revision.objectId()));
    }

    /** A shared transaction rolls back its joined stages in reverse order. Keep later independent changes. */
    public static void restoreChanges(Map<Object, Object> before, Map<Object, Object> after) {
        var current = CURRENT.get();
        synchronized (current) {
            var participants = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            participants.addAll(before.keySet());
            participants.addAll(after.keySet());
            for (Object participant : participants) {
                Object prior = before.get(participant), end = after.get(participant), live = current.get(participant);
                if (prior == end) continue;
                if (live == end) {
                    if (prior == null) remove(participant); else put(participant, prior);
                    continue;
                }
                var old = revisions(prior);
                var changed = revisions(end);
                var retained = new java.util.HashMap<>(revisions(live));
                var keys = new java.util.HashSet<>(old.keySet());
                keys.addAll(changed.keySet());
                for (String key : keys) {
                    if (retained.get(key) != changed.get(key)) continue;
                    if (old.containsKey(key)) retained.put(key, old.get(key)); else retained.remove(key);
                }
                if (!retained.equals(revisions(live))) restoreParticipant(participant, prior, live, retained);
            }
        }
    }

    private static Map<String, Revision> revisions(Object baseline) {
        return baseline instanceof Baseline data ? data.revisions() : Map.of();
    }

    private static void restoreParticipant(Object participant, Object prior, Object live, Map<String, Revision> retained) {
        if (retained.equals(revisions(prior))) {
            if (prior == null) remove(participant); else put(participant, prior);
        } else if (live instanceof Baseline data) {
            put(participant, new Baseline(data.facts(), data.platform(), Map.copyOf(retained)));
        }
    }

    public static void restore(Map<Object, Object> checkpoint) {
        var current = CURRENT.get();
        synchronized (current) {
            var touched = new java.util.ArrayList<Object>(current.keySet());
            current.clear();
            current.putAll(checkpoint);
            touched.addAll(checkpoint.keySet());
            syncAll(touched);
        }
    }

    public static void execute(Runnable action) {
        var previous = CURRENT.get();
        var scoped = Collections.synchronizedMap(new IdentityHashMap<Object, Object>());
        CURRENT.set(scoped);
        try { action.run(); } finally {
            CURRENT.set(previous);
            List<Object> touched;
            synchronized (scoped) { touched = new java.util.ArrayList<>(scoped.keySet()); }
            syncAll(touched);
        }
    }

    public static Runnable bind(Runnable action) {
        var shared = CURRENT.get();
        return () -> {
            var previous = CURRENT.get(); CURRENT.set(shared);
            try { action.run(); } finally { CURRENT.set(previous); }
        };
    }
}
