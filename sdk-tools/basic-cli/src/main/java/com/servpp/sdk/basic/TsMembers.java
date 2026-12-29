package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.expr.AssignExpression;
import com.servpp.lang.models.app.expr.IAssignOperation;
import com.servpp.lang.models.app.expr.Reference;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.TsNestEmitter.quote;
import static com.servpp.sdk.basic.TsNestEmitter.unsupported;

final class TsMembers {
    private final SppDomain domain;
    private final TsRepository repository;
    private final List<MemberStorage> layouts;

    TsMembers(SppDomain domain, TsRepository repository) throws CompilationException {
        this.domain = domain;
        this.repository = repository;
        var definitions = new LinkedHashSet<>(MemberStorage.played(domain));
        for (var table : domain.getRuleBlock().getAllTables().values())
            for (var field : table.getEntity().getSppFieldList())
                if (field.memberStorage() != null) definitions.add(field.memberStorage());
        layouts = definitions.stream().sorted(Comparator.comparing(MemberStorage::links)).toList();
        for (var layout : layouts) {
            var binding = domain.boundCollection(layout.array());
            if (binding != null && (!binding.params().isEmpty()
                    || !binding.implementation().matches("spp[.]lib[.][A-Za-z][A-Za-z0-9]*")
                    || TsMembers.class.getResource("/ts-nest/src/" + binding.implementation().replace('.', '/') + ".ts") == null))
                throw unsupported("APP collection implementation on " + layout.array().getParent().getName()
                        + "." + layout.array().getName());
            var member = repository.table(layout.element().getName());
            var order = layout.element().getField(layout.order());
            if (member == null || member.keys().size() != (scoped(member) ? 2 : 1)
                    || !Set.of("String", "int", "long").contains(memberKey(member).field().getType().getName())
                    || member.relationships() != null
                    || member.model().getSppFieldList().stream().anyMatch(field -> field.memberStorage() != null))
                throw unsupported("shared member storage for " + layout.array().getParent().getName()
                        + "." + layout.array().getName() + " without a scalar member key and a flat member row");
            if (member.model().getSppFieldList().stream().anyMatch(field -> "DateTime".equals(field.getType().getName())))
                throw unsupported("shared member storage for " + layout.array().getParent().getName()
                        + "." + layout.array().getName() + " with a DateTime member field");
            if (order == null || order.getArrayDimension() != 0 || !layout.numeric()
                    && !Set.of("String", "char", "Date").contains(order.getType().getName()))
                throw unsupported("shared member ordering by " + layout.element().getName() + "." + layout.order());
        }
    }

    /** An owner-scoped member row (SPP_OWNER, key): its key is unique only per array instance of one owner. */
    static boolean scoped(SpringDomainEmitter.Table member) {
        return member.column(SpringDomainEmitter.OWNER_PROPERTY) != null;
    }

    /** The member's own key column: after SPP_OWNER on an owner-scoped row. */
    private static SpringDomainEmitter.Column memberKey(SpringDomainEmitter.Table member) {
        return scoped(member) ? member.keys().get(1) : member.key();
    }

    /** Whether {@code type} is the element of a stored collection with a system-wide key (its reads are stored members). */
    boolean globalElement(String type) {
        return layouts.stream().anyMatch(layout -> layout.element().getName().equals(type)
                && !scoped(repository.table(layout.element().getName())));
    }

    boolean present() {
        return !layouts.isEmpty();
    }

    /** Whether some owner stores its members under the composite object id of a foreign key ({@code settlement.ts}). */
    boolean compositeOwners() {
        return layouts.stream().anyMatch(layout -> layout.ownerKeyFacts(domain).size() > 1);
    }

    /**
     * The key the members of {@code layout} are stored under, from {@code owner}: the owner key fact; for an owner key that
     * is a foreign key, the referenced key fact, or the composite object id of its facts in key order
     * ({@link MemberStorage#ownerKeyFacts}), as the other targets store it; null when a part is missing.
     */
    private String ownerKey(MemberStorage layout, String owner) {
        var facts = layout.ownerKeyFacts(domain);
        String reference = owner + "." + layout.ownerKey();
        if (facts.size() == 1 && facts.getFirst().equals(layout.ownerKey())) return reference;
        var parts = facts.stream().map(fact -> owner + "." + fact).toList();
        if (parts.size() == 1) return "(" + reference + " == null ? null : " + parts.getFirst() + ")";
        return "(" + reference + " == null || " + parts.stream().map(part -> part + " == null").collect(Collectors.joining(" || "))
                + " ? null : compositeKey([" + String.join(", ", parts) + "]))";
    }

    List<String> relations() {
        return layouts.stream().flatMap(layout -> java.util.stream.Stream.of(
                layout.links(), layout.links() + "_ord", layout.links() + "_ref")).toList();
    }

    String ddl() {
        return layouts.stream().flatMap(layout -> layout.ddl().stream())
                .collect(Collectors.joining(";\n", "", layouts.isEmpty() ? "" : ";\n"));
    }

    static List<MemberStorage> of(SppClass owner) {
        return owner.getSppFieldList().stream().map(SppField::memberStorage).filter(Objects::nonNull).toList();
    }

    static boolean mutates(SppService service) {
        return MemberStorage.mutations(service, false).stream().anyMatch(field -> field.memberStorage() != null);
    }

    private static String load(MemberStorage layout) {
        return "load" + layout.array().getParent().getName() + "_" + layout.array().getName();
    }

    static void emitLoads(StringBuilder ts, String indent, String module, List<MemberStorage> layouts,
                          String db, String owner) {
        for (var layout : layouts)
            ts.append(indent).append("await ").append(module).append(".").append(load(layout)).append("(")
                    .append(db).append(", ").append(owner).append(");\n");
    }

    /** As {@link #emitLoads}, but only when the owner has a key: an owner without one keeps the members the request brought. */
    static void emitKeyedLoads(StringBuilder ts, String indent, String module, List<MemberStorage> layouts,
                               String db, String owner) {
        for (var layout : layouts)
            ts.append(indent).append("if (").append(owner).append("?.").append(layout.ownerKey()).append(" != null) await ")
                    .append(module).append(".").append(load(layout)).append("(").append(db).append(", ").append(owner)
                    .append(");\n");
    }

    private static String writeBack(MemberStorage layout) {
        return "writeBack" + layout.array().getParent().getName() + "_" + layout.array().getName();
    }

    /**
     * Whether the owner's update writes changed members of {@code layout} back: a member row
     * with ordinary columns. A member row with quantum columns carries no row revision on ts-nest, and its update<Member>
     * has no version compare-and-set (the version column applies to rows without quantum columns): its image is carried by a
     * revision-less storage revision of its own, replaced on every write, and its write has no concurrency check (gap).
     */
    private boolean writesBack(MemberStorage layout) {
        var member = repository.table(layout.element().getName());
        return member != null && !member.ordinary().isEmpty();
    }

    /** Whether the owner's update writes back members of at least one of its stored collections. */
    boolean writesBack(SppClass owner) {
        return of(owner).stream().anyMatch(this::writesBack);
    }

    /** After the owner's built-in update: the write-back of each of its stored collections that has one. */
    void emitWriteBacks(StringBuilder ts, String indent, String module, SppClass owner, String value) {
        emitWriteBacks(ts, indent, module, owner, value, false);
    }

    /**
     * {@code loadedOnly}: an APP persist upsert writes the owner the request carries, so only members this call loaded
     * from storage (or added with {@code +=}) have a baseline and are written; members the request carries are not.
     */
    void emitWriteBacks(StringBuilder ts, String indent, String module, SppClass owner, String value, boolean loadedOnly) {
        for (var layout : of(owner))
            if (writesBack(layout))
                ts.append(indent).append("await ").append(module).append(".").append(writeBack(layout)).append("(trx, ")
                        .append(value).append(loadedOnly ? ", true" : "").append(");\n");
    }

    /**
     * After the owner's built-in insert (or persist insert, or an insertIfAbsent that inserted): the members the request
     * supplied inside the owner's stored collections are stored in the same transaction, each through {@code change<Owner>_<field>},
     * the path of {@code +=} (same order key, key across owners and baseline). The owner's collection is rebuilt in order as
     * the members are added.
     */
    /** Whether {@code owner} has a stored member collection whose supplied members its insert stores. */
    boolean stores(SppClass owner) {
        return of(owner).stream().anyMatch(layouts::contains);
    }

    void emitInserts(StringBuilder ts, String indent, String module, SppClass owner, String value) {
        for (var layout : of(owner)) {
            if (!layouts.contains(layout)) continue;
            String field = layout.array().getName();
            ts.append(indent).append("{\n")
                    .append(indent).append("  const $supplied = ").append(value).append(".").append(field).append(" ?? [];\n")
                    .append(indent).append("  ").append(value).append(".").append(field).append(" = [];\n")
                    .append(indent).append("  for (const $m of $supplied) await ").append(module).append(".").append(change(layout))
                    .append("(trx, ").append(value).append(", $m, true);\n")
                    // A keyed owner's insert gives it a stored view also when it supplied no members (native
                    // JdbcMembers.insertSupplied), so a later += in the same call reaches it; an owner without a key keeps a plain list.
                    .append(indent).append("  if (").append(value).append(".").append(layout.ownerKey()).append(" != null) ").append(module).append(".markStoredMembers(")
                    .append(value).append(".").append(field).append(");\n")
                    .append(indent).append("}\n");
        }
    }

    /** Whether the member key of {@code layout} is a text fact. */
    private static boolean text(MemberStorage layout) {
        return "String".equals(layout.element().getField(layout.key()).getType().getName());
    }

    static String change(MemberStorage layout) {
        return "change" + layout.array().getParent().getName() + "_" + layout.array().getName();
    }

    void emit(TsNestEmitter project) throws IOException, CompilationException {
        if (!present()) return;
        var ts = new StringBuilder("""
                import { sql, type Kysely, type Selectable, type Transaction } from 'kysely';
                import { decimal } from './decimal';
                import * as model from './model';
                import { Rejection } from './problem';
                import * as repository from './repository';
                import { orderMembers, deferMemberCleanup, memberKey } from './member-transactions';
                import { canonicalBlank } from './text';

                // += and -= need an owner whose collection is a stored view (native: a JdbcMembers view): the list that a
                // read built, or the list of a keyed owner's insert (with or without supplied members). The mark is on the list itself, so a rolled
                // back transaction, which puts the owner's previous list back (checkpointParticipants), puts the mark back too.
                const storedViews = new WeakSet<object>();

                export function markStoredMembers(list: unknown) {
                  if (typeof list === 'object' && list !== null) storedViews.add(list);
                }

                export function requireStoredMembers(list: unknown) {
                  if (typeof list !== 'object' || list === null || !storedViews.has(list))
                    throw new Rejection('STORED_COLLECTION_OWNER_REQUIRED');
                }

                """);
        if (layouts.stream().anyMatch(layout -> scoped(repository.table(layout.element().getName()))))
            ts.insert(ts.indexOf("import { canonicalBlank }"), "import { enterMemberScope, leaveMemberScope, memberOwner, memberScope, rememberMemberOwner, takeVacatedMember, vacateMember } from './member-transactions';\n");
        if (layouts.stream().anyMatch(layout -> !scoped(repository.table(layout.element().getName()))))
            ts.insert(ts.indexOf("import { canonicalBlank }"), "import { forgetStoredMember, isStoredMember, rememberStoredMember } from './member-transactions';\n");
        if (compositeOwners()) ts.insert(ts.indexOf("import { canonicalBlank }"), "import { compositeKey } from './settlement';\n");
        boolean images = layouts.stream().anyMatch(this::writesBack);
        if (images) ts.append("""
                import { storageRevision, rememberStorageRevision, writeStoredJson } from './wire';
                import { writeDateColumn } from './dates';
                import { encodeStoredText } from './text';

                // the baseline image of each member row as read, inserted or last written, keyed by
                // its storage revision object, so a restored revision (checkpointParticipants) restores its image with it.
                const memberImages = new WeakMap<object, { key: string; image: string }>();

                """);
        var imports = new TreeSet<String>();
        for (var layout : layouts) {
            var binding = domain.boundCollection(layout.array());
            if (binding != null) imports.add(binding.implementation());
        }
        for (String implementation : imports) {
            String module = implementation.replace('.', '/');
            project.copy("src/" + module + ".ts");
            ts.insert(0, "import { " + implementation.substring(implementation.lastIndexOf('.') + 1)
                    + " } from './" + module + "';\n");
        }
        var imaged = new HashSet<String>();
        for (var layout : layouts) {
            var member = repository.table(layout.element().getName());
            String type = member.model().getName();
            String table = member.name();
            boolean scoped = scoped(member);
            String key = memberKey(member).name();
            String keyClause = "m." + key;
            String encodedKey = repository.keyValue(member, memberKey(member), TsRepository.fact("value", layout.key()));
            String linksName = quote(layout.links());
            // An owner-scoped row is found by the array instance it belongs to as well as by its key.
            String ownerClause = scoped ? " AND m." + member.column(SpringDomainEmitter.OWNER_PROPERTY).name() + " = ${scope}" : "";
            String field = layout.array().getName();
            String owner = layout.array().getParent().getName();
            String links = layout.links().toLowerCase(Locale.ROOT);
            String rows = "Selectable<repository.Database[" + table + "]>";
            if (!member.hasQuantum()) rows += " & { sppRevision: string }";
            var binding = domain.boundCollection(layout.array());
            String queue = "queue" + owner + "_" + field;
            if (binding != null) {
                String implementation = binding.implementation();
                ts.append("function ").append(queue).append("(items: model.").append(type).append("[] | null) {\n")
                        .append("  return new ").append(implementation.substring(implementation.lastIndexOf('.') + 1))
                        .append("(items, item => String(item.").append(layout.key())
                        .append("), item => item.").append(layout.order()).append(", ").append(layout.numeric()).append(");\n}\n\n");
            }
            ts.append("export async function ").append(load(layout))
                    .append("(db: Kysely<repository.Database>, owner: model.").append(owner).append(") {\n")
                    .append("  const id = ").append(ownerKey(layout, "owner")).append(";\n")
                    .append("  if (id == null) return;\n")
                    .append(scoped ? "  const scope = memberScope(" + linksName + ", String(id));\n" : "")
                    .append("  const { rows } = await sql<").append(rows).append(">`\n")
                    .append("    SELECT m.*").append(repository.sharedMemberRevision(member))
                    .append(" FROM ").append(links).append(" l JOIN ").append(table).append(" m\n")
                    .append("      ON CAST(").append(keyClause).append(" AS text) = l.member_key").append(ownerClause).append("\n")
                    .append("    WHERE l.owner_key = ${String(id)} ORDER BY l.sort_key, l.ordinal`.execute(db);\n")
                    .append("  owner.").append(field).append(" = rows.map((row) => {\n")
                    .append("    const value = model.read").append(type).append("({});\n")
                    .append("    repository.hydrate").append(type).append("(value, row);\n")
                    .append(writesBack(layout) ? "    remember" + type + "(value);\n" : "")
                    .append(scoped ? "    enterMemberScope(null, value, scope);\n" : "")
                    .append("    return value;\n  });\n")
                    .append(binding == null ? "" : "  owner." + field + " = " + queue + "(owner." + field + ").values();\n")
                    .append("  markStoredMembers(owner.").append(field).append(");\n}\n\n");
            if (writesBack(layout) && imaged.add(type)) {
                ts.append("function image").append(type).append("(value: model.").append(type).append("): string {\n")
                        .append("  return JSON.stringify([");
                var columns = new ArrayList<String>();
                for (var column : member.ordinary())
                    columns.add(TsRepository.encodeValue(member, column, TsRepository.fact("value", column.property()), true));
                ts.append(String.join(", ", columns)).append("]);\n}\n\n")
                        .append("function remember").append(type).append("(value: model.").append(type).append(") {\n")
                        .append("  ").append(member.hasQuantum() ? "let" : "const").append(" revision = storageRevision(value);\n");
                if (member.hasQuantum())
                    ts.append("  if (revision === null) {\n")
                            .append("    revision = { key: JSON.stringify([").append(table).append(scoped ? ", memberOwner(value)" : "")
                            .append(", memberKey(").append(encodedKey).append(")]), revision: '' };\n")
                            .append("    rememberStorageRevision(value, revision);\n  }\n");
                ts.append("  if (revision !== null) memberImages.set(revision, { key: memberKey(").append(encodedKey)
                        .append("), image: image").append(type).append("(value) });\n}\n\n");
            }
            if (writesBack(layout)) {
                // Called by the owner's update right after the owner row: each loaded member whose ordinary columns differ
                // from its image is written by update<Member> (its spp_version compare-and-set); an unchanged one costs no statement.
                ts.append("export async function ").append(writeBack(layout)).append("(trx: Transaction<repository.Database>, owner: model.")
                        .append(owner).append(", loadedOnly = false) {\n")
                        .append("  for (const value of owner.").append(field).append(" ?? []) {\n")
                        .append("    const revision = storageRevision(value);\n")
                        .append("    const baseline = revision === null ? undefined : memberImages.get(revision);\n")
                        .append("    if (loadedOnly && baseline === undefined) continue;\n")
                        .append("    if (baseline !== undefined && baseline.key !== memberKey(").append(encodedKey)
                        .append(")) throw new Rejection('MEMBER_KEY_CHANGED');\n")
                        .append("    if (baseline !== undefined && baseline.image === image").append(type).append("(value)) continue;\n")
                        .append("    await repository.update").append(type).append("(trx, value);\n")
                        .append(member.hasQuantum() ? "    rememberStorageRevision(value, null);\n" : "")
                        .append("    remember").append(type).append("(value);\n  }\n}\n\n");
            }

            ts.append("export async function ").append(change(layout)).append("(trx: Transaction<repository.Database>, ")
                    .append("owner: model.").append(owner).append(", value: model.").append(type)
                    .append(" | null, add: boolean) {\n")
                    .append("  if (value == null) throw new Rejection('MEMBER_KEY_REQUIRED');\n")
                    .append("  const id = memberKey(").append(ownerKey(layout, "owner")).append(");\n")
                    .append("  const key = memberKey(").append(encodedKey).append(");\n")
                    // An empty text key could never be addressed again: refused where a member joins (insert, +=); a -= of
                    // one an earlier version stored still goes through. Not trimmed: spaces are a key.
                    .append(text(layout) ? "  if (add && value." + layout.key() + " === '') throw new Rejection('MEMBER_KEY_REQUIRED');\n" : "");
            if (scoped)
                // A member already stored under this array instance keeps its row. Any other (new, or moved here from
                // another instance) gets a row of its own; a row already there means the number is taken here.
                ts.append("  const scope = memberScope(").append(linksName).append(", id);\n")
                        // A number this transaction removed from this array instance is free again here: another
                        // object taking it replaces the old row now.
                        .append("  if (add) {\n")
                        .append("    const vacated = takeVacatedMember(trx, JSON.stringify([").append(quote(table)).append(", scope, key]));\n")
                        .append("    if (vacated !== undefined && vacated.value !== value) await vacated.replace();\n")
                        .append("  }\n")
                        .append("  if (add && memberOwner(value) !== scope) {\n")
                        .append("    rememberMemberOwner(value, scope);\n")
                        .append("    try {\n")
                        .append("      await repository.insert").append(type).append("(trx, value, 'insert');\n")
                        .append("    } catch (error) {\n")
                        .append("      if (error instanceof Rejection && error.code === 'PERSISTENCE_ALREADY_EXISTS') throw new Rejection('MEMBER_KEY_NOT_UNIQUE');\n")
                        .append("      throw error;\n    }\n  }\n");
            else {
                // A system-wide key. Whether the object is already the stored member is known before the insert (the
                // cross-owner check of the link below uses it), and whether this call inserted its row is the insert's
                // result: a skipped insert of an object that is not the stored member is a new object colliding with a
                // stored key.
                ts.append("  const $held = add && isStoredMember(value);\n");
                if (writesBack(layout))
                    ts.append("  const $inserted = add ? await repository.insert").append(type).append("(trx, value, 'insertIfAbsent') : false;\n");
                else ts.append("  if (add) await repository.insert").append(type).append("(trx, value, 'insertIfAbsent');\n");
            }
            ts.append("  const row = await sql<").append(rows).append(">`SELECT m.*")
                    .append(repository.sharedMemberRevision(member)).append(" FROM ").append(table)
                    .append(" m WHERE ").append(keyClause).append(" = ${key}").append(ownerClause).append(" FOR UPDATE`.execute(trx);\n")
                    .append("  if (row.rows.length === 0) {\n")
                    .append("    if (!add) return;\n")
                    .append("    throw new Rejection('PERSISTENCE_NOT_FOUND');\n  }\n")
                    .append("  if (add) {\n");
            if (writesBack(layout))
                // The baseline of an added member is the stored row as this transaction holds it.
                ts.append("    const $stored = model.read").append(type).append("({});\n")
                        .append("    repository.hydrate").append(type).append("($stored, row.rows[0]);\n")
                        .append("    remember").append(type).append("($stored);\n")
                        // A new object carrying the key of a stored member (its insert was skipped and nothing read it): the
                        // stored row is kept and the new object's values are dropped (app-collection-bindings.md); the
                        // owner's update never writes it over the stored row. An owner-scoped array keeps its own row.
                        .append(scoped ? "    rememberStorageRevision(value, storageRevision($stored));\n"
                                : "    if (!$inserted && !$held) value = $stored;\n"
                                + "    else rememberStorageRevision(value, storageRevision($stored));\n");
            if (scoped)
                // The same number twice in one array instance: a business refusal, not a storage error.
                ts.append("    try {\n")
                        .append("      await sql`INSERT INTO ").append(links).append(" (owner_key, member_key, sort_key)\n")
                        .append("        VALUES (${id}, ${key}, ${value.").append(layout.order()).append("?.toString() ?? null})`.execute(trx);\n")
                        .append("    } catch (error) {\n")
                        .append("      if ((error as { code?: unknown }).code === '23505') throw new Rejection('MEMBER_KEY_NOT_UNIQUE');\n")
                        .append("      throw error;\n    }\n")
                        .append("    enterMemberScope(trx, value, scope);\n");
            else
                // A system-wide key: a new member must not take the key of a stored member another owner of this
                // collection holds (both owners would share the row). One statement links and checks; a duplicate
                // (the order key) in one array is the business rejection MEMBER_WRITE_FAILED, as on native.
                ts.append("    const $sort = value.").append(layout.order()).append("?.toString() ?? null;\n")
                        .append("    try {\n")
                        .append("      const linked = $held\n")
                        .append("        ? await sql`INSERT INTO ").append(links).append(" (owner_key, member_key, sort_key) VALUES (${id}, ${key}, ${$sort})`.execute(trx)\n")
                        .append("        : await sql`INSERT INTO ").append(links).append(" (owner_key, member_key, sort_key) SELECT ${id}, ${key}, ${$sort}\n")
                        .append("            WHERE NOT EXISTS (SELECT 1 FROM ").append(links).append(" WHERE member_key = ${key} AND owner_key <> ${id})`.execute(trx);\n")
                        .append("      if (linked.numAffectedRows === 0n) throw new Rejection('MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS');\n")
                        .append("    } catch (error) {\n")
                        .append("      if ((error as { code?: unknown }).code === '23505') throw new Rejection('MEMBER_WRITE_FAILED');\n")
                        .append("      throw error;\n    }\n")
                        .append("    rememberStoredMember(value);\n");
            if (binding != null)
                ts.append("    owner.").append(field).append(" = ").append(queue).append("(owner.").append(field)
                        .append(").insert(value);\n");
            else ts.append("    owner.").append(field).append(" = orderMembers(owner.").append(field)
                    .append(", value, (item) => item.").append(layout.order()).append(", ").append(layout.numeric()).append(");\n");
            ts.append("    markStoredMembers(owner.").append(field).append(");\n")
                    .append("    return;\n  }\n")
                    .append("  const removed = await sql`DELETE FROM ").append(links)
                    .append(" WHERE owner_key = ${id} AND member_key = ${key}`.execute(trx);\n")
                    .append("  if (removed.numAffectedRows === 0n) return;\n");
            for (var column : member.columns()) {
                if (!column.field().isQuantum()) continue;
                ts.append("  if (!decimal(row.rows[0][").append(column.name()).append("]).isZero())\n")
                        .append("    throw new Rejection('QUANTUM_REMOVE_NONZERO');\n");
            }
            if (binding != null)
                ts.append("  owner.").append(field).append(" = ").append(queue).append("(owner.").append(field)
                        .append(").remove(value);\n");
            else ts.append("  owner.").append(field).append(" = (owner.").append(field)
                    .append(" ?? []).filter((item) => String(item.").append(layout.key()).append(") !== String(value.")
                    .append(layout.key()).append("));\n");
            ts.append("  markStoredMembers(owner.").append(field).append(");\n");
            if (scoped) {
                // Only this instance's own links can still reference its row.
                String ownerColumn = member.column(SpringDomainEmitter.OWNER_PROPERTY).name();
                ts.append("  leaveMemberScope(trx, value, scope);\n")
                        // Taken again in this transaction by another object: the old row goes at once, when this
                        // instance no longer links it and its quantum values are still zero.
                        .append("  vacateMember(trx, JSON.stringify([").append(quote(table)).append(", scope, key]), value, async () => {\n")
                        .append("    const linked = await sql`SELECT 1 FROM ").append(links).append(" WHERE owner_key = ${id} AND member_key = ${key}`.execute(trx);\n")
                        .append("    if (linked.rows.length !== 0) throw new Rejection('MEMBER_KEY_NOT_UNIQUE');\n")
                        .append("    const held = await sql<").append(rows).append(">`SELECT m.* FROM ").append(table)
                        .append(" m WHERE ").append(keyClause).append(" = ${key}").append(ownerClause).append(" FOR UPDATE`.execute(trx);\n");
                for (var column : member.columns()) {
                    if (!column.field().isQuantum()) continue;
                    ts.append("    if (held.rows.length !== 0 && !decimal(held.rows[0][").append(column.name()).append("]).isZero())\n")
                            .append("      throw new Rejection('QUANTUM_REMOVE_NONZERO');\n");
                }
                ts.append("    await sql`DELETE FROM ").append(table).append(" WHERE ").append(ownerColumn).append(" = ${scope} AND ")
                        .append(key).append(" = ${key}\n")
                        .append("      AND NOT EXISTS (SELECT 1 FROM ").append(links).append(" WHERE owner_key = ${id} AND member_key = ${key})`.execute(trx);\n")
                        .append("    if (memberOwner(value) === scope) rememberMemberOwner(value, null);\n")
                        .append("  });\n")
                        .append("  deferMemberCleanup(trx, async () => {\n")
                        .append("    const deleted = await sql`DELETE FROM ").append(table).append(" WHERE ").append(ownerColumn).append(" = ${scope} AND ")
                        .append(key).append(" = ${key}\n")
                        .append("      AND NOT EXISTS (SELECT 1 FROM ").append(links).append(" WHERE owner_key = ${id} AND member_key = ${key})\n")
                        .append("    `.execute(trx);\n")
                        // A deleted row is no longer this member's: appended again, it is a new row.
                        .append("    if (deleted.numAffectedRows !== 0n && memberOwner(value) === scope) rememberMemberOwner(value, null);\n")
                        .append("  });\n}\n\n");
                continue;
            }
            ts.append("  deferMemberCleanup(trx, async () => {\n")
                    .append("    const deleted = await sql`DELETE FROM ").append(table).append(" WHERE ").append(key).append(" = ${key}\n");
            for (var other : layouts) if (other.element() == layout.element())
                ts.append("      AND NOT EXISTS (SELECT 1 FROM ").append(other.links().toLowerCase(Locale.ROOT))
                        .append(" WHERE member_key = ${key})\n");
            // A deleted row is no longer this member's: appended again, it is a new member.
            ts.append("    `.execute(trx);\n    if (deleted.numAffectedRows !== 0n) forgetStoredMember(value);\n  });\n}\n\n");
        }
        project.write("src/member-views.ts", ts.toString());
    }

    static MemberStorage assignment(SppService service, AssignExpression assignment) {
        if (!(assignment.getLeft() instanceof Reference reference)
                || !(assignment.getOperation() instanceof IAssignOperation operation)
                || !Set.of("+", "-").contains(Objects.toString(operation.getAssocOperation(), ""))) return null;
        var parts = reference.getValue().split("\\.");
        var participant = service.getLocalVar(parts[0]);
        if (parts.length != 2 || participant == null || !(participant.getType() instanceof SppClass owner)) return null;
        var field = owner.getField(parts[1]);
        return field == null ? null : field.memberStorage();
    }

    static boolean addition(AssignExpression assignment) {
        return "+".equals(((IAssignOperation) assignment.getOperation()).getAssocOperation());
    }

    static void emitChange(StringBuilder ts, String indent, SppService service, TsExpressions expressions,
                           Map<String, String> aliases, MemberStorage layout, AssignExpression assignment)
            throws CompilationException {
        emitChange(ts, indent, service, expressions, aliases, layout, assignment, expressions.value(assignment.getRight()));
    }

    /** {@code value}: the member row, evaluated by the caller (a deferred removal passes the row it captured). */
    static void emitChange(StringBuilder ts, String indent, SppService service, TsExpressions expressions,
                           Map<String, String> aliases, MemberStorage layout, AssignExpression assignment, String value)
            throws CompilationException {
        String owner = ((Reference) assignment.getLeft()).getValue().split("\\.")[0];
        boolean add = addition(assignment);
        String prefix = service.memberNumbers.get(layout.element().getName() + "." + layout.key());
        ts.append(indent).append("{\n").append(indent).append("  const $value = ").append(value).append(";\n");
        // the owner check comes first, before a business number is allocated for the member (native JdbcMembers.change)
        ts.append(indent).append("  $members.requireStoredMembers(").append(TsScenarios.readPath(aliases.getOrDefault(owner, owner)))
                .append(".").append(layout.array().getName()).append(");\n");
        if (prefix != null && add) {
            String path = "$value." + layout.key();
            ts.append(indent).append("  if ($value !== null && (").append(path).append(" == null || ")
                    .append(path).append(".trim() === '')) ").append(path).append(" = ")
                    .append(quote(prefix + "-")).append(" + uuid7();\n");
        }
        ts.append(indent).append("  await $members.").append(change(layout)).append("(trx, ")
                .append(TsScenarios.readPath(aliases.getOrDefault(owner, owner))).append(", $value, ").append(add).append(");\n")
                .append(indent).append("}\n");
    }
}
