package com.servpp.lang.emit.native_;

import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.PersistenceRule;
import com.servpp.lang.models.app.PersistenceVersion;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * NGR S3: the typed repository writes of a generated update. Each APP persistence rule (operation, key paths, version
 * check, projection to the player row, blank keys) becomes straight-line code here, at generation time: getter chains
 * for keys and versions, the canonical blank spelling, the write call of the rule's operation and the snapshot
 * bookkeeping. The generated service never builds or reads a rule object.
 */
final class RepoWriteEmit {
    private RepoWriteEmit() { }

    private static final String RW = "com.servpp.service.repository.RepositoryWrites";
    private static final String SNAP = "com.servpp.service.repository.RepositoryParticipantSnapshots";
    private static final String LDS = "com.servpp.service.runtime.LocalDomainServices";

    /** One write: the stored type, the operation, the key paths (performer keys as {@code @performer:T.p}), blank keys. */
    record Write(String type, String operation, List<String> keys, Map<String, String> blankKeys) { }

    static String modelType(SppClass cls) {
        return cls.getBasePackage() + "." + cls.getDomainName() + ".model." + cls.getName();
    }

    private static String accessor(SppField field) {
        return Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1);
    }

    private static String str(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String operation(String declared) {
        return declared.equals("insertIfAbsent") ? "INSERT_IF_ABSENT" : declared.toUpperCase(java.util.Locale.ROOT);
    }

    private static SppClass classOf(SppService self, SppLocalVar parameter, String type) {
        if (parameter != null && parameter.getType() instanceof SppClass cls && !cls.getSppFieldList().isEmpty()) return cls;
        if (self.declaringDomain != null && self.declaringDomain.getSppClass(type) instanceof SppClass cls) return cls;
        throw new IllegalStateException("SPP_REPOSITORY_WRITE: no model for " + type + " (" + self.getFuncName() + ")");
    }

    /** Local names are numbered per emitted member, so the output does not depend on what was generated before. */
    private static final ThreadLocal<int[]> COUNTER = ThreadLocal.withInitial(() -> new int[1]);

    private static String fresh(String base) { return base + (COUNTER.get()[0]++); }

    private static void restart() { COUNTER.get()[0] = 0; }

    /**
     * Statements that set {@code result} (declared Object) to the value at {@code path} of {@code target} (a typed
     * expression of {@code cls}): a null-safe getter chain; a {@code @storageIdentity} segment reads the private
     * identity of its owner.
     */
    static void chain(StringBuilder j, String indent, SppService self, SppClass cls, String target, String path, String result) {
        String[] segments = path.split("\\.");
        String current = target;
        SppClass owner = cls;
        var close = new StringBuilder();
        if (segments.length > 1) j.append(indent).append(result).append(" = null;\n");
        String in = indent;
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            boolean last = i == segments.length - 1;
            if (segment.equals("@storageIdentity")) {
                if (!last) throw new IllegalStateException("SPP_REPOSITORY_WRITE: storage identity inside " + path + " (" + self.getFuncName() + ")");
                j.append(in).append(result).append(" = ").append(RW).append(".storageIdentity(").append(current).append(", ").append(str(owner.getName())).append(");\n");
                break;
            }
            SppField field = owner == null ? null : owner.getField(segment);
            if (field == null)
                throw new IllegalStateException("SPP_REPOSITORY_WRITE: " + path + " has no property " + segment + " (" + self.getFuncName() + ")");
            if (last) {
                j.append(in).append(result).append(" = ").append(current).append(".get").append(accessor(field)).append("();\n");
            } else {
                if (!(field.getType() instanceof SppClass next) || field.getArrayDimension() != 0)
                    throw new IllegalStateException("SPP_REPOSITORY_WRITE: " + path + " is not a property path (" + self.getFuncName() + ")");
                String var = fresh("$sppS");
                j.append(in).append("var ").append(var).append(" = ").append(current).append(".get").append(accessor(field)).append("();\n");
                j.append(in).append("if (").append(var).append(" != null) {\n");
                close.insert(0, in + "}\n");
                in = in + "    ";
                current = var;
                owner = next;
            }
        }
        j.append(close);
    }

    /** Statements that declare {@code idVar} as the object id of {@code value} (typed {@code cls}) for {@code write}. */
    static void objectId(StringBuilder j, String indent, SppService self, Write write, SppClass cls, String value, String idVar) {
        if (write.keys().equals(List.of("@generatedIdentity"))) {
            j.append(indent).append("String ").append(idVar).append(" = ").append(SNAP).append(".identityOrCreate(").append(value).append(", ").append(str(write.type())).append(");\n");
            return;
        }
        if (write.keys().isEmpty()) {
            j.append(indent).append("if (true) throw new IllegalStateException(\"PERSISTENCE_MISSING_KEY\");\n");
            j.append(indent).append("String ").append(idVar).append(" = null;\n");
            return;
        }
        var parts = new ArrayList<String>();
        for (String path : write.keys()) {
            if (path.equals("@singleton")) { parts.add("\"singleton\""); continue; }
            String part = fresh("$sppK");
            j.append(indent).append("Object ").append(part).append(";\n");
            if (path.equals("@storageIdentity")) {
                j.append(indent).append(part).append(" = ").append(RW).append(".storageIdentity(").append(value).append(", ").append(str(write.type())).append(");\n");
            } else if (path.startsWith("@performer:")) {
                String source = path.substring("@performer:".length());
                int separator = source.indexOf('.');
                if (separator < 1) throw new IllegalStateException("SPP_REPOSITORY_WRITE: performer key " + path + " (" + self.getFuncName() + ")");
                String type = source.substring(0, separator);
                SppClass performer = classOf(self, null, type);
                String var = fresh("$sppP");
                j.append(indent).append("var ").append(var).append(" = (").append(modelType(performer)).append(") ").append(RW).append(".performer(")
                        .append(value).append(", ").append(str(write.type())).append(", ").append(str(type)).append(");\n");
                chain(j, indent, self, performer, var, source.substring(separator + 1), part);
            } else chain(j, indent, self, cls, value, path, part);
            String blank = write.blankKeys().get(path);
            parts.add(RW + ".key(" + part + ", " + (blank == null ? "null" : blank) + ")");
        }
        j.append(indent).append("String ").append(idVar).append(" = ").append(parts.size() == 1 && !parts.get(0).startsWith("\"")
                ? parts.get(0) : RW + ".id(" + String.join(", ", parts) + ")").append(";\n");
    }

    /** A blank key part is stored in its canonical form, whichever blank spelling the participant carries. */
    static void canonicalize(StringBuilder j, String indent, Write write, SppClass cls, String value) {
        write.blankKeys().forEach((path, blank) -> {
            if (path.contains(".") || path.startsWith("@")) return;
            SppField field = cls.getField(path);
            if (field == null || field.getArrayDimension() != 0 || !"String".equals(field.getJavaType())) return;
            String c = fresh("$sppB");
            j.append(indent).append("{ String ").append(c).append(" = ").append(value).append(".get").append(accessor(field)).append("(); ")
                    .append("if (").append(blank).append(".matches(").append(c).append(") && !").append(blank).append(".canonical().equals(").append(c)
                    .append(")) ").append(value).append(".set").append(accessor(field)).append("(").append(blank).append(".canonical()); }\n");
        });
    }

    /**
     * The write of one stored row: its id, canonical blank keys, the identity check of a versioned write and the call of
     * the rule's operation. {@code expected}/{@code expectedId} name the captured baseline, or are null without version.
     */
    static void writeRow(StringBuilder j, String indent, SppService self, Write write, SppClass cls, String value, String repo,
                         PersistenceVersion version, boolean internalBaseline, String expected, String expectedId,
                         String roleArgument) {
        writeRow(j, indent, self, write, cls, value, repo, version, internalBaseline, expected, expectedId, roleArgument, false);
    }

    /** {@code ownerCopy}: {@code value} is a copy of the stored owner, so its stored collections hold member copies. */
    static void writeRow(StringBuilder j, String indent, SppService self, Write write, SppClass cls, String value, String repo,
                         PersistenceVersion version, boolean internalBaseline, String expected, String expectedId,
                         String roleArgument, boolean ownerCopy) {
        String id = fresh("$sppId");
        objectId(j, indent, self, write, cls, value, id);
        canonicalize(j, indent, write, cls, value);
        if (expectedId != null) j.append(indent).append(RW).append(".sameIdentity(").append(expectedId).append(", ").append(id).append(");\n");
        String type = str(write.type());
        // Inside an update body ($sppTx open; not the spptest seed writes): a SAGA stage records the object's stored rows
        // first, for automatic technical compensation if a later stage fails. Outside a SAGA stage it does nothing.
        if ("$sppRepo".equals(repo))
            j.append(indent).append("com.servpp.service.ngr.SagaStageImages.beforeWrite($sppTx, this, ").append(repo).append(", ")
                    .append(type).append(", ").append(id).append(", ").append(value).append(");\n");
        switch (operation(write.operation())) {
            case "INSERT_IF_ABSENT" -> {
                // A hit stores nothing, so the supplied members follow only a row this call inserted.
                boolean members = suppliesMembers(cls, repo, ownerCopy);
                if (members) j.append(indent).append("if (");
                else j.append(indent);
                j.append(repo).append(members ? ".insertIfAbsentWritten(" : ".insertIfAbsent(").append(type).append(", ").append(id).append(", ").append(value).append(")");
                if (members) {
                    j.append(") {\n");
                    insertMembers(j, indent + "    ", self, cls, value, repo, ownerCopy);
                    j.append(indent).append("}\n");
                } else j.append(";\n");
            }
            case "INSERT" -> {
                j.append(indent).append(repo).append(".insert(").append(type).append(", ").append(id).append(", ").append(value).append(");\n")
                        .append(indent).append(SNAP).append(".remember(").append(value).append(", ").append(repo).append(", ").append(type).append(", ").append(id).append(");\n");
                insertMembers(j, indent, self, cls, value, repo, ownerCopy);
            }
            case "UPSERT" -> {
                // An upsert that inserts the owner stores the members the request supplied, like the built-in insert.
                // One that hits the stored owner stores the changed existing members like the built-in update, but
                // only members this call loaded from storage (the owner is the request's, its members are not stored
                // state); the members the request carries are accepted and not written.
                // (insertIfAbsent writes nothing on a hit, members included: no write-back above.)
                if (suppliesMembers(cls, repo, ownerCopy)) {
                    j.append(indent).append("if (").append(repo).append(".saveWritten(").append(type).append(", ").append(id).append(", ").append(value).append(")) {\n");
                    insertMembers(j, indent + "    ", self, cls, value, repo, ownerCopy);
                    j.append(indent).append("} else {\n");
                    writeBackMembers(j, indent + "    ", self, cls, value, repo, ownerCopy, true);
                    j.append(indent).append("}\n");
                } else {
                    j.append(indent).append(repo).append(".save(").append(type).append(", ").append(id).append(", ").append(value).append(");\n");
                    writeBackMembers(j, indent, self, cls, value, repo, ownerCopy, true);
                }
            }
            case "DELETE" -> {
                // The key-only delete has no revision argument. Compare under the transaction's
                // row lock when the participant has a read identity. Keep key-only deletes available.
                if ("$sppRepo".equals(repo) && self.declaringDomain != null
                        && self.declaringDomain.getRuleBlock().isSystemServiceEnabled("optimisticConcurrency")
                        && self.declaringDomain.resolveAppTable(write.type()) != null) {
                    String args = ", this.$sppRepositorySupplier.get(), " + type + ", " + id + ")";
                    j.append(indent).append("if (").append(SNAP).append(".objectIdentity(").append(value).append(", ").append(type).append(").isPresent()) {\n")
                            .append(indent).append("    var $read = ").append(SNAP).append(".requireRevision(").append(value).append(args).append(";\n")
                            .append(indent).append("    var $locked = ").append(repo).append(".findForUpdate(").append(type).append(", ").append(id)
                            .append(", ").append(modelType(cls)).append(".class).orElseThrow(() -> new IllegalStateException(\"PERSISTENCE_NOT_FOUND\"));\n")
                            .append(indent).append("    if (!$read.equals(").append(SNAP).append(".requireRevision($locked").append(args)
                            .append(")) throw new IllegalStateException(\"PERSISTENCE_VERSION_CONFLICT\");\n")
                            .append(indent).append("}\n");
                }
                j.append(indent).append(repo).append(".delete(").append(type).append(", ").append(id).append(");\n");
            }
            case "UPDATE" -> {
                if (version == null) {
                    j.append(indent).append(repo).append(".updateFromRead(").append(type).append(", ").append(id).append(", ").append(value).append(");\n");
                    writeBackMembers(j, indent, self, cls, value, repo, ownerCopy);
                    carryRoleWriteRevision(j, indent, roleArgument, value, type, id);
                    return;
                }
                String proposed = version.proposed().getObjectIdPath();
                if (proposed.startsWith("@platform:")) {
                    if (!version.advanceVersion()) {
                        j.append(indent).append("if (true) throw new IllegalStateException(\"PLATFORM_VERSION_REQUIRES_ADVANCE\");\n");
                        return;
                    }
                    j.append(indent).append(repo).append(".compareAndSetPlatform(").append(type).append(", ").append(id).append(", ").append(value).append(", ")
                            .append(str(proposed.substring("@platform:".length()))).append(", ").append(expected).append(");\n");
                    j.append(indent).append(SNAP).append(".remember(").append(value).append(", ").append(repo).append(", ").append(type).append(", ").append(id).append(");\n");
                    writeBackMembers(j, indent, self, cls, value, repo, ownerCopy);
                    carryRoleWriteRevision(j, indent, roleArgument, value, type, id);
                    return;
                }
                if (version.advanceVersion()) advance(j, indent, self, cls, value, proposed, expected);
                j.append(indent).append(repo).append(".compareAndSet(").append(type).append(", ").append(id).append(", ").append(value).append(", ")
                        .append(str(proposed)).append(", ").append(expected).append(");\n");
                if (internalBaseline) j.append(indent).append(SNAP).append(".remember(").append(value).append(");\n");
                writeBackMembers(j, indent, self, cls, value, repo, ownerCopy);
                carryRoleWriteRevision(j, indent, roleArgument, value, type, id);
            }
            default -> throw new IllegalStateException("SPP_REPOSITORY_WRITE: operation " + write.operation() + " (" + self.getFuncName() + ")");
        }
    }

    /**
     * the built-in update of an owner also stores the changed existing members of its stored
     * collections, right after the owner row (book ch.15: the update saves the complete facts). None for a member
     * row without an ordinary fact. UPSERT writes them back too when it hits the stored owner;
     * INSERT_IF_ABSENT/INSERT/DELETE do not (an INSERT, or an UPSERT that inserts the owner, stores the supplied members
     * instead, see insertMembers).
     */
    private static void writeBackMembers(StringBuilder j, String indent, SppService self, SppClass cls, String value, String repo,
                                         boolean copy) {
        writeBackMembers(j, indent, self, cls, value, repo, copy, false);
    }

    /** {@code loadedOnly}: member copies of a projected owner that were not loaded in this call are skipped, not refused. */
    private static void writeBackMembers(StringBuilder j, String indent, SppService self, SppClass cls, String value, String repo,
                                         boolean copy, boolean loadedOnly) {
        if (cls == null) return;
        for (var field : cls.getSppFieldList()) {
            var layout = field.memberStorage();
            if (layout == null || !layout.writable()) continue;
            // A copy of the owner (a played-role update) holds copies of the members: they are written through a
            // view of the owner's stored collection. A concurrency: snapshot member table takes its
            // revisions from the snapshot store of the repository that writes the owner.
            String owner = "$sppMembersOwner";
            String key = RepoEmit.memberOwnerKey(self, owner, layout);
            j.append(indent).append("com.servpp.service.repository.JdbcMembers.").append(loadedOnly ? "writeBackLoaded" : "writeBack").append("(").append(value).append(", ")
                    .append(value).append(".get").append(accessor(field)).append("()").append(", ").append(copy)
                    .append(", ").append(owner).append(" -> ").append(key).append(" == null ? null : ")
                    .append(RepoEmit.memberView(self, field, key, "java.util.",
                            RepoEmit.snapshotMember(self, layout.element()) ? repo : null)).append(");\n");
        }
    }

    /** Whether the built-in insert of {@code cls} stores members its request supplied: a service's own owner with stored collections. */
    private static boolean suppliesMembers(SppClass cls, String repo, boolean copy) {
        return cls != null && !copy && "$sppRepo".equals(repo) && cls.getSppFieldList().stream().anyMatch(field -> field.memberStorage() != null);
    }

    /**
     * The built-in insert of an owner also stores the members of its stored collections that the request supplied inside
     * it, right after the owner row, in the same transaction: each goes through the path of {@code +=}
     * ({@link com.servpp.service.repository.JdbcMembers#change}), so the order key, the key across owners and the baseline
     * are those of {@code +=}. No numbering here: a {@code number(...)} rule is only accepted on a service with a {@code +=}
     * body (APP_MEMBER_NUMBER), never on the built-in insert. The owner's collection becomes the stored view, as after a read. Not for the
     * copy of a played role, nor a spptest seed (they do not run in a service's transaction).
     */
    private static void insertMembers(StringBuilder j, String indent, SppService self, SppClass cls, String value, String repo, boolean copy) {
        if (!suppliesMembers(cls, repo, copy)) return;
        for (var field : cls.getSppFieldList()) {
            var layout = field.memberStorage();
            if (layout == null) continue;
            String owner = "$sppMembersOwner";
            String key = RepoEmit.memberOwnerKey(self, owner, layout);
            j.append(indent).append(value).append(".set").append(accessor(field)).append("(com.servpp.service.repository.JdbcMembers.insertSupplied(")
                    .append(value).append(", ").append(value).append(".get").append(accessor(field)).append("(), ")
                    .append(owner).append(" -> ").append(key).append(" == null ? null : ")
                    .append(RepoEmit.memberView(self, field, key, "java.util.",
                            RepoEmit.snapshotMember(self, layout.element()) ? repo : null))
                    .append("));\n");
        }
    }

    private static void carryRoleWriteRevision(StringBuilder j, String indent, String roleArgument, String value, String type, String id) {
        if (roleArgument != null)
            j.append(indent).append(SNAP).append(".carryRoleWriteRevision(").append(value).append(", ")
                    .append(roleArgument).append(", ").append(type).append(", ").append(id).append(");\n");
    }

    /** Sets the advanced explicit version (expected + 1) on the proposed path, in the declared numeric type. */
    private static void advance(StringBuilder j, String indent, SppService self, SppClass cls, String value, String path, String expected) {
        String[] segments = path.split("\\.");
        String owner = value;
        SppClass ownerClass = cls;
        for (int i = 0; i < segments.length - 1; i++) {
            SppField field = ownerClass == null ? null : ownerClass.getField(segments[i]);
            if (field == null || !(field.getType() instanceof SppClass next) || field.getArrayDimension() != 0)
                throw new IllegalStateException("SPP_REPOSITORY_WRITE: version path " + path + " (" + self.getFuncName() + ")");
            String var = fresh("$sppO");
            j.append(indent).append("var ").append(var).append(" = ").append(RW).append(".versionTarget(").append(owner).append(".get").append(accessor(field)).append("());\n");
            owner = var;
            ownerClass = next;
        }
        SppField property = ownerClass == null ? null : ownerClass.getField(segments[segments.length - 1]);
        if (property == null) {
            j.append(indent).append("if (true) throw new IllegalStateException(\"PERSISTENCE_VERSION_SETTER_REQUIRED\");\n");
            return;
        }
        String next = RW + ".nextVersion(" + expected + ")";
        String converted = switch (property.getJavaType()) {
            case "long", "Long", "java.lang.Long" -> next + ".longValueExact()";
            case "int", "Integer", "java.lang.Integer" -> next + ".intValueExact()";
            case "BigDecimal", "java.math.BigDecimal" -> next;
            case "BigInteger", "java.math.BigInteger" -> next + ".toBigIntegerExact()";
            default -> null;
        };
        if (converted == null) {
            j.append(indent).append("if (true) throw new IllegalStateException(\"PERSISTENCE_VERSION_TYPE_UNSUPPORTED\");\n");
            return;
        }
        j.append(indent).append(owner).append(".set").append(accessor(property)).append("(").append(converted).append(");\n");
    }

    // ----- one persistence rule of the service

    private record Rule(int index, PersistenceRule rule, Write write, SppLocalVar parameter, SppClass cls, boolean collection,
                        PersistenceVersion version, SppService.PersistenceProjection projection, SppClass rowClass) { }

    private static List<Rule> rules(SppService self) {
        var result = new ArrayList<Rule>();
        var rules = self.scopeItem.getPersistenceRules();
        var parameters = self.serviceBody.getSppLocalVarList();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            var version = self.scopeItem.getPersistenceVersions().stream().filter(v -> v.proposed().argumentIndex() == rule.argumentIndex()).findFirst().orElse(null);
            var keys = rule.keys().stream().map(k -> k.getObjectType().equals(rule.objectType()) ? k.getObjectIdPath() : "@performer:" + k.objectPath()).toList();
            var projection = self.persistenceProjections.get(rule.argumentIndex());
            String keyOwner = projection == null ? rule.objectType() : projection.player().getName();
            var blanks = new LinkedHashMap<String, String>();
            for (var key : rule.keys()) {
                if (!key.getObjectType().equals(rule.objectType())) continue;
                String literal = RepoEmit.blankKeyLiteral(self, keyOwner, key.getObjectIdPath());
                if (literal != null) blanks.put(key.getObjectIdPath(), "$SPP_BLANK_" + i + "_" + blanks.size());
            }
            SppLocalVar parameter = rule.argumentIndex() >= 0 && rule.argumentIndex() < parameters.size() ? parameters.get(rule.argumentIndex()) : null;
            SppClass cls = parameter == null ? null : classOf(self, parameter, rule.objectType());
            result.add(new Rule(i, rule, new Write(rule.objectType(), rule.operation(), keys, blanks), parameter, cls,
                    parameter != null && parameter.getArrayDimension() > 0, version, projection, projection == null ? cls : projection.player()));
        }
        return result;
    }

    /** EXT-4. A prepared insert may create the owner of a position used by the preceding group.
     * Use precisely the same key as its repository write. No JDBC row is inserted here. */
    static String openings(SppService self, com.servpp.lang.models.SppServiceCall call, String frame, String indent) {
        if (!self.hasPersistenceRules()) return "";
        restart();
        var out = new StringBuilder();
        for (var rule : rules(self)) {
            var write = rule.write();
            if (!List.of("insert", "upsert", "insertIfAbsent").contains(write.operation())
                    || rule.projection() != null || rule.cls() == null || !TxEmit.hasQuantumFields(rule.cls())
                    || !write.blankKeys().isEmpty() || write.keys().contains("@generatedIdentity")) continue;
            var input = call.getSppParameterList().get(rule.rule().argumentIndex()).getNameCall();
            out.append(indent).append("for (var $row : ").append(RW).append(".members(").append(input).append(")) {\n")
                    .append(indent).append("    var $owner = (").append(modelType(rule.cls())).append(") $row;\n");
            objectId(out, indent + "    ", self, write, rule.cls(), "$owner", "$id");
            for (var field : rule.cls().getSppFieldList()) if (field.isQuantum())
                out.append(indent).append("    ").append(frame).append(".context().getQuantumEntanglementBoundary().addOpening(")
                        .append(str(write.type() + "." + field.getName())).append(", $id);\n");
            out.append(indent).append("}\n");
        }
        return out.toString();
    }

    /** The blank-key constants of the service's rules (declared once, used by the typed writes). */
    private static String blankConstants(SppService self) {
        var j = new StringBuilder();
        var rules = self.scopeItem.getPersistenceRules();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            var projection = self.persistenceProjections.get(rule.argumentIndex());
            String keyOwner = projection == null ? rule.objectType() : projection.player().getName();
            int n = 0;
            for (var key : rule.keys()) {
                if (!key.getObjectType().equals(rule.objectType())) continue;
                String literal = RepoEmit.blankKeyLiteral(self, keyOwner, key.getObjectIdPath());
                if (literal != null) j.append("    private static final com.servpp.service.repository.BlankKey $SPP_BLANK_").append(i).append("_").append(n++)
                        .append(" = ").append(literal).append(";\n");
            }
        }
        return j.toString();
    }

    private static boolean keyedByIdentity(List<String> keys) {
        return keys.stream().anyMatch(path -> path.startsWith("@performer:") || "@storageIdentity".equals(path) || path.endsWith(".@storageIdentity"));
    }

    private static String fieldMap(Map<String, String> fields) {
        if (fields.isEmpty()) return "java.util.Map.of()";
        return fields.entrySet().stream().map(e -> "java.util.Map.entry(" + str(e.getKey()) + ", " + str(e.getValue()) + ")")
                .collect(Collectors.joining(", ", "java.util.Map.ofEntries(", ")"));
    }

    /** Members of the generated class: repository binding, scope, the written-rows footprint and the spptest seeds. */
    static String members(SppService self) {
        restart();
        String prefix = "com.servpp.service.repository.";
        var j = new StringBuilder();
        j.append(blankConstants(self));
        j.append("    private java.util.function.Supplier<").append(prefix).append("ObjectRepository> $sppRepositorySupplier;\n");
        j.append("    @Override public void configureRepositoryWrites(java.util.function.Supplier<").append(prefix).append("ObjectRepository> repository) { this.$sppRepositorySupplier = repository; }\n");
        j.append("    @Override public Object getRepositoryTransactionResource() {\n");
        j.append("        if ($sppRepositorySupplier == null) throw new IllegalStateException(\"PERSISTENCE_REPOSITORY_REQUIRED\");\n");
        j.append("        return $sppRepositorySupplier.get().transactionResourceIdentity();\n    }\n");
        j.append("    @Override public void executeInRepositoryScope(Runnable action) {\n");
        j.append("        if ($sppRepositorySupplier == null) throw new IllegalStateException(\"PERSISTENCE_REPOSITORY_REQUIRED\");\n");
        j.append("        $sppRepositorySupplier.get().executeInTransaction(action);\n    }\n");
        // Stored rows the update writes, for conflict detection between parallel updates.
        j.append("    @Override public java.util.Set<String> repositoryFootprint(Object[] arguments) {\n");
        j.append("        var rows = new java.util.HashSet<String>();\n        try {\n");
        for (Rule rule : rules(self)) {
            int index = rule.rule().argumentIndex();
            j.append("            if (arguments == null || ").append(index < 0 ? "true" : "arguments.length <= " + index).append(") return java.util.Set.of(\"*\");\n");
            if (index < 0) continue;
            boolean identityKeyed = rule.projection() == null && (rule.write().keys().equals(List.of("@generatedIdentity"))
                    || rule.write().keys().equals(List.of("@storageIdentity")));
            j.append("            for (Object m : ").append(RW).append(".members(arguments[").append(index).append("])) {\n");
            j.append("                if (m == null) continue;\n");
            if (identityKeyed) j.append("                ").append(SNAP).append(".objectIdentity(m, ").append(str(rule.write().type())).append(").ifPresent(id -> rows.add(")
                    .append(str(rule.write().type() + "#")).append(" + id));\n");
            else j.append("                rows.add(").append(str(rule.write().type() + "#*")).append(");\n");
            j.append("            }\n");
        }
        j.append("        } catch (RuntimeException unknown) { return java.util.Set.of(\"*\"); }\n        return rows;\n    }\n");
        // spptest fixtures: the insert rules of argument 0 without projection or version.
        var seeds = new ArrayList<String>();
        for (Rule rule : rules(self)) {
            if (rule.rule().argumentIndex() != 0 || rule.projection() != null || rule.version() != null) continue;
            String op = operation(rule.write().operation());
            if (!op.equals("INSERT") && !op.equals("INSERT_IF_ABSENT")) continue;
            if (self.declaringDomain == null || !(self.declaringDomain.getSppClass(rule.write().type()) instanceof SppClass seedClass)
                    || seedClass.getSppFieldList().isEmpty()) continue;
            var body = new StringBuilder();
            writeRow(body, "                ", self, rule.write(), seedClass, "v", "r", null, false, null, null, null);
            seeds.add("            new " + RW + ".Seed(" + str(rule.write().type()) + ", " + modelType(seedClass) + ".class, java.util.List.of("
                    + rule.write().keys().stream().map(RepoWriteEmit::str).collect(Collectors.joining(", ")) + "), (r, value) -> {\n"
                    + "                var v = (" + modelType(seedClass) + ") value;\n" + body + "            })");
        }
        if (!seeds.isEmpty()) {
            j.append("    @Override public java.util.List<").append(RW).append(".Seed> repositorySeeds() {\n        return java.util.List.of(\n")
                    .append(String.join(",\n", seeds)).append(");\n    }\n");
        }
        return j.toString();
    }

    static boolean hasSeeds(SppService self) {
        for (Rule rule : rules(self)) {
            if (rule.rule().argumentIndex() != 0 || rule.projection() != null || rule.version() != null) continue;
            String op = operation(rule.write().operation());
            if ((op.equals("INSERT") || op.equals("INSERT_IF_ABSENT")) && self.declaringDomain != null
                    && self.declaringDomain.getSppClass(rule.write().type()) instanceof SppClass cls && !cls.getSppFieldList().isEmpty()) return true;
        }
        return false;
    }

    /** Before the body: the bound repository, and the baseline of every versioned write. */
    static String preparation(SppService self) {
        restart();
        var j = new StringBuilder("        var $sppRepo = " + RW + ".open(this.$sppRepositorySupplier, $sppTx);\n");
        for (Rule rule : rules(self)) {
            var version = rule.version();
            if (version == null) continue;
            int i = rule.index();
            String op = operation(rule.write().operation());
            if (op.equals("DELETE")) { j.append("        if (true) throw new IllegalStateException(\"PERSISTENCE_DELETE_VERSION_UNSUPPORTED\");\n"); continue; }
            if (rule.parameter() == null) { j.append("        if (true) throw new IllegalStateException(\"PERSISTENCE_ARGUMENT_NOT_FOUND\");\n"); continue; }
            String arg = rule.parameter().getName();
            String expectedPath = version.expected().getObjectIdPath();
            int expectedIndex = version.expected().argumentIndex();
            var parameters = self.serviceBody.getSppLocalVarList();
            if (rule.collection()) {
                j.append("        java.util.Map<Object, Object[]> $sppV").append(i).append(" = new java.util.IdentityHashMap<>();\n");
                if (expectedIndex != rule.rule().argumentIndex()) {
                    j.append("        if (true) throw new IllegalStateException(\"PERSISTENCE_COLLECTION_VERSION_REQUIRES_INTERNAL_BASELINE\");\n");
                    continue;
                }
                j.append("        if (").append(arg).append(" != null) { var $sppSeen = new java.util.HashSet<String>();\n");
                j.append("            for (var $sppM : ").append(arg).append(") {\n");
                writeBaseline(j, "                ", self, rule, rule.cls(), "$sppM");
                j.append("                String $sppEi;\n");
                expectedIdentity(j, "                ", self, rule, "$sppM", rule.cls(), "$sppBase", "$sppEi");
                j.append("                ").append(RW).append(".distinct($sppSeen, $sppEi);\n");
                j.append("                Object $sppEv;\n");
                expectedValue(j, "                ", self, expectedPath, "$sppM", rule.cls(), "$sppBase", "$sppEv");
                j.append("                $sppV").append(i).append(".put($sppM, new Object[]{$sppEv, $sppEi});\n            }\n        }\n");
                continue;
            }
            SppLocalVar expectedParameter = expectedIndex >= 0 && expectedIndex < parameters.size() ? parameters.get(expectedIndex) : null;
            if (expectedParameter == null) { j.append("        if (true) throw new IllegalStateException(\"PERSISTENCE_ARGUMENT_NOT_FOUND\");\n"); continue; }
            SppClass baseClass = classOf(self, expectedParameter, rule.write().type());
            j.append("        Object $sppV").append(i).append(";\n        String $sppI").append(i).append(";\n        {\n");
            if (expectedIndex == rule.rule().argumentIndex()) writeBaseline(j, "            ", self, rule, baseClass, arg);
            else j.append("            var $sppBase = (").append(modelType(baseClass)).append(") ").append(expectedParameter.getName()).append(";\n");
            expectedValue(j, "            ", self, expectedPath, arg, baseClass, "$sppBase", "$sppV" + i);
            expectedIdentity(j, "            ", self, rule, arg, baseClass, "$sppBase", "$sppI" + i);
            j.append("        }\n");
        }
        return j.toString();
    }

    private static void writeBaseline(StringBuilder j, String indent, SppService self, Rule rule, SppClass cls, String participant) {
        j.append(indent).append("var $sppBase = (").append(modelType(cls)).append(") ").append(SNAP)
                .append(".requireForWrite(").append(participant).append(", $sppRepo, ").append(str(rule.write().type())).append(", () -> {\n");
        j.append(indent).append("    String $sppReadKey;\n");
        expectedIdentity(j, indent + "    ", self, rule, participant, cls, participant, "$sppReadKey");
        j.append(indent).append("    return $sppReadKey;\n").append(indent).append("});\n");
    }

    private static void expectedValue(StringBuilder j, String indent, SppService self, String path, String participant, SppClass baseClass,
                                      String baseline, String result) {
        if (path.startsWith("@platform:"))
            j.append(indent).append(result).append(" = ").append(SNAP).append(".platform(").append(participant).append(", ")
                    .append(str(path.substring("@platform:".length()))).append(");\n");
        else chain(j, indent, self, baseClass, baseline, path, result);
    }

    private static void expectedIdentity(StringBuilder j, String indent, SppService self, Rule rule, String participant, SppClass baseClass,
                                         String baseline, String result) {
        if (keyedByIdentity(rule.write().keys())) {
            j.append(indent).append(result).append(" = ").append(RW).append(".storageIdentity(").append(participant).append(", ").append(str(rule.write().type())).append(");\n");
            return;
        }
        String id = fresh("$sppBid");
        j.append(indent).append("{\n");
        objectId(j, indent + "    ", self, rule.write(), baseClass, baseline, id);
        j.append(indent).append("    ").append(result).append(" = ").append(id).append(";\n").append(indent).append("}\n");
    }

    /** After the body: the writes of the rules, in declaration order. */
    static String completion(SppService self) {
        restart();
        var j = new StringBuilder();
        for (Rule rule : rules(self)) {
            int i = rule.index();
            if (rule.parameter() == null) { j.append("        if (true) throw new IllegalStateException(\"PERSISTENCE_ARGUMENT_NOT_FOUND\");\n"); continue; }
            String arg = rule.parameter().getName();
            String type = modelType(rule.cls());
            j.append("        {\n            var $sppT = ").append(RW).append(".target(").append(arg).append(");\n");
            if (rule.collection()) {
                j.append("            for (var $sppItem : $sppT) {\n");
                j.append("                var $sppM = (").append(type).append(") ").append(RW).append(".target($sppItem);\n");
                if (rule.version() != null) {
                    j.append("                Object[] $sppE = ").append(RW).append(".baseline($sppV").append(i).append(", $sppM);\n");
                    write(j, "                ", self, rule, "$sppM", "$sppE[0]", "(String) $sppE[1]");
                } else write(j, "                ", self, rule, "$sppM", null, null);
                j.append("            }\n");
            } else if (rule.version() != null) write(j, "            ", self, rule, "$sppT", "$sppV" + i, "$sppI" + i);
            else write(j, "            ", self, rule, "$sppT", null, null);
            j.append("        }\n");
        }
        return j.toString();
    }

    /** One participant of a rule: projected onto its player row when APP declares a projection, else written itself. */
    private static void write(StringBuilder j, String indent, SppService self, Rule rule, String value, String expected, String expectedId) {
        boolean internal = rule.version() != null && rule.version().expected().argumentIndex() == rule.rule().argumentIndex();
        var projection = rule.projection();
        if (projection == null) {
            writeRow(j, indent, self, rule.write(), rule.cls(), value, "$sppRepo", rule.version(), internal, expected, expectedId, value);
            return;
        }
        SppClass player = projection.player();
        String playerType = modelType(player);
        Map<String, String> fields = projection.binding().fields();
        var reversed = new LinkedHashMap<String, String>();
        fields.forEach((field, roleField) -> reversed.put(roleField, field));
        boolean update = operation(rule.write().operation()).equals("UPDATE");
        String in = indent;
        j.append(in).append("{\n");
        in = indent + "    ";
        j.append(in).append("Object $sppPerformer = com.servpp.service.runtime.RoleArgumentAliases.original(").append(value).append(");\n");
        j.append(in).append("boolean $sppPlayed = false;\n");
        if (projection.requiresPerformer()) {
            j.append(in).append("if (!(").append("$sppPerformer instanceof ").append(playerType).append(")) {\n");
            j.append(in).append("    Object $sppP = ").append(LDS).append(".playedPerformer($sppPerformer);\n");
            j.append(in).append("    if ($sppP == null) $sppP = ").append(LDS).append(".playedPerformer(").append(value).append(");\n");
            j.append(in).append("    if ($sppP != null) { $sppPerformer = $sppP; $sppPlayed = true; }\n");
            j.append(in).append("}\n");
        }
        j.append(in).append("boolean $sppUpdatesPerformer = ").append(update ? "$sppPerformer instanceof " + playerType : "false").append(";\n");
        if (projection.requiresPerformer())
            j.append(in).append("if (!$sppUpdatesPerformer) throw new IllegalStateException(\"PERSISTENCE_UPDATE_PERFORMER_REQUIRED\");\n");
        j.append(in).append(playerType).append(" $sppPlayer;\n");
        j.append(in).append("if ($sppUpdatesPerformer) {\n");
        j.append(in).append("    $sppPlayer = (").append(playerType).append(") com.servpp.service.runtime.ParticipantCopies.copy($sppPerformer);\n");
        // A play reads only the mapped facts; the row's other facts must be written back unchanged.
        j.append(in).append("    if ($sppPlayed) {\n");
        String rowId = fresh("$sppRid");
        objectId(j, in + "        ", self, rule.write(), player, "$sppPlayer", rowId);
        var all = new LinkedHashMap<String, String>();
        for (SppField field : player.getSppFieldList()) all.put(field.getName(), field.getName());
        j.append(in).append("        var $sppStored = $sppRepo.hydrate(").append(str(rule.write().type())).append(", ").append(rowId).append(", new ").append(playerType).append("());\n");
        j.append(in).append("        ").append(LDS).append(".mergeRole($sppPlayer, $sppStored, ").append(fieldMap(all)).append(");\n");
        j.append(in).append("    }\n");
        j.append(in).append("    ").append(LDS).append(".mergeRole($sppPlayer, ").append(value).append(", ").append(fieldMap(reversed)).append(");\n");
        j.append(in).append("} else $sppPlayer = ").append(LDS).append(".projectRole(").append(value).append(", ").append(playerType).append(".class, ").append(fieldMap(fields)).append(");\n");
        writeRow(j, in, self, rule.write(), player, "$sppPlayer", "$sppRepo", rule.version(), internal, expected, expectedId, value, true);
        j.append(in).append(LDS).append(".mergeRole(").append(value).append(", $sppPlayer, ").append(fieldMap(fields)).append(");\n");
        j.append(in).append(SNAP).append(".transfer($sppPlayer, ").append(value).append(");\n");
        // A successful write to the performer's row advances its own revision.
        j.append(in).append("if ($sppUpdatesPerformer) ").append(SNAP).append(".transfer($sppPlayer, $sppPerformer);\n");
        j.append(indent).append("}\n");
    }

    /** The owned performers of a role argument with APP tables: each performer row written with the role's keys. */
    static String ownedRoleWrites(SppService self) {
        var j = new StringBuilder();
        for (var write : self.ownedRoleWrites) {
            var parameter = self.serviceBody.getLocalVar(write.participantIndex());
            SppClass performer = write.performer();
            String type = modelType(performer);
            j.append("        for (Object $sppRole : ").append(RW).append(".members(").append(parameter.getName()).append(")) {\n");
            j.append("            var $sppOwned = (").append(type).append(") ").append(RW).append(".target(").append(RoleEmit.roleMapper(self, write.mapper()))
                    .append(".materialize($sppRole).get(").append(str(performer.getName())).append("));\n");
            writeRow(j, "            ", self, new Write(performer.getName(), write.operation(), write.keys(), Map.of()), performer, "$sppOwned",
                    "$sppRepo", null, false, null, null, null);
            j.append("        }\n");
        }
        return j.toString();
    }
}
