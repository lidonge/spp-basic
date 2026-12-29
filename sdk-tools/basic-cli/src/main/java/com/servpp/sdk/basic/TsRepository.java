package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.BlankPolicy;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.SpringDomainEmitter.encodesJdbcText;
import static com.servpp.sdk.basic.TsNestEmitter.*;
import static com.servpp.sdk.basic.TsExpressions.numeric;
import com.servpp.sdk.basic.SpringDomainEmitter.Column;
import com.servpp.sdk.basic.SpringDomainEmitter.Table;

final class TsRepository {
    private final SppDomain domain;
    private final Map<String, Table> tables = new LinkedHashMap<>();
    private final Map<String, Set<String>> versionPaths = new HashMap<>();
    private final TsMembers members;
    private final Set<String> detached = new HashSet<>();

    String durableBinding(SppService service) throws CompilationException {
        String model = TsScenarios.parameters(service).getFirst().getType().getName();
        var table = table(model);
        if (table == null || table.hasQuantum() || table.relationships() != null || members.stores(table.model())
                || table.column(SpringDomainEmitter.OWNER_PROPERTY) != null)
            throw unsupported("detached insert requires an ordinary row on " + service.getFuncName());
        detached.add(model);
        String policy = service.getTechnicalBindings().getFirst().implementation().configuration().get("fsync");
        return "{ name: " + TsTrace.name(service) + ", table: " + table.name() + ", fsync: " + json(policy) + " }";
    }

    TsRepository(SppDomain domain) throws CompilationException {
        this.domain = domain;
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppService service) || service.getScopeItem() == null) continue;
            for (var version : service.getScopeItem().getPersistenceVersions()) {
                var field = version.proposed();
                versionPaths.computeIfAbsent(field.getObjectType(), ignored -> new TreeSet<>()).add(field.getObjectIdPath());
            }
        }
        var storage = new SpringDomainEmitter(null, domain, "spp");
        var names = new HashSet<String>();
        for (var app : new TreeMap<>(domain.getRuleBlock().getAllTables()).values()) {
            Table table = storage.table(app);
            if (!app.isVersioned()) snapshotTables.add(table.model().getName());
            if (!names.add(table.name()) || tables.putIfAbsent(table.model().getName(), table) != null)
                throw unsupported("multiple bindings for " + table.name());
            if (table.columns().stream().anyMatch(column -> column.field().getArrayDimension() > 1))
                throw unsupported("multidimensional storage on " + table.name());
        }
        if (hasQuantum() && tables.values().stream().anyMatch(table -> table.name().equals("\"SPP_TRANSFER_JOURNAL\"")))
            throw unsupported("reserved transfer journal table");
        if (TsRequests.needed(domain) && names.contains("\"SPP_REQUEST_OUTCOMES\""))
            throw unsupported("reserved request outcomes table");
        members = new TsMembers(domain, this);
    }

    TsMembers members() { return members; }

    /** Tables declared {@code concurrency: snapshot}: they keep PostgreSQL's own row revision (xmin), which any writer advances. */
    private final Set<String> snapshotTables = new HashSet<>();

    private boolean versioned(Table table) { return !table.hasQuantum() && !snapshotTables.contains(table.model().getName()); }
    private String revisionExpression(Table table) { return snapshotTables.contains(table.model().getName()) ? "xmin::text" : "spp_version::text"; }

    /** A DateTime column: TIMESTAMP(3) WITH TIME ZONE, read as epoch milliseconds computed by PostgreSQL. */
    static boolean instant(Column column) {
        return column.field().getArrayDimension() == 0 && "DateTime".equals(column.field().getType().getName());
    }

    /** The row key holding the epoch milliseconds of a DateTime column (see {@link #selectInstants}). */
    private static String instantAlias(Column column) {
        return column.name().substring(0, column.name().length() - 1) + "$ms\"";
    }

    /**
     * The epoch milliseconds of every DateTime column of the table, selected next to the row: the read never goes through
     * node-pg's timestamp parsing or the process time zone.
     */
    static String selectInstants(Table table) {
        var selects = new StringBuilder();
        for (var column : table.columns())
            if (instant(column))
                selects.append(".select(sql<string>`(extract(epoch from ").append(column.name())
                        .append(") * 1000)::bigint::text`.as(").append(instantAlias(column)).append("))");
        return selects.toString();
    }

    /** The DateTime helpers of a storage, query or service file of a domain that has a DateTime. */
    static String instantImport(SppDomain domain, String from) {
        return domain.usesDateTime() ? "import { readInstantColumn, writeInstantColumn, writeInstantJson, writeStoredInstantJson } from '" + from + "datetimes';\n" : "";
    }

    /** Whether stored facts of this field hold a DateTime (a DateTime[] field, or a participant with one inside). */
    static boolean instantsInside(com.servpp.lang.models.SppLocalVar field, java.util.Set<Object> seen) {
        if (field == null || field.getType() == null) return false;
        if ("DateTime".equals(field.getType().getName())) return true;
        if (!(field.getType() instanceof com.servpp.lang.models.SppClass type) || !seen.add(type)) return false;
        for (var member : type.getSppFieldList()) if (instantsInside(member, seen)) return true;
        return false;
    }

    /** The writer of an inline performer column: the DateTime-aware one when the performer holds a DateTime. */
    private static String performerJson(Table table) {
        return instantsInside(table.model().getField(table.performer().property()), new java.util.HashSet<>())
                ? "writeInstantJson" : "JSON.stringify";
    }

    String selectRevision(Table table) {
        return table.hasQuantum() ? "" : ".select(sql<string>`" + revisionExpression(table) + "`.as('sppRevision'))";
    }

    String sharedMemberRevision(Table table) {
        return table.hasQuantum() ? "" : ", m." + revisionExpression(table) + " AS \"sppRevision\"";
    }

    SppDomain domain() {
        return domain;
    }

    String domainName() {
        return domain.getName();
    }

    Table table(String model) {
        return tables.get(model);
    }

    Table playerTable(SppClass role) throws CompilationException {
        var direct = table(role.getName());
        if (direct != null) return direct;
        // A role played by a fact of another domain is read and written through that domain's table, as the Spring
        // target resolves it from the play declaration; a same-named entity table of this domain is not its player.
        // (A table declared for the role itself is the role's own storage and stays authoritative.)
        if (domain.getRuleBlock().getRolePlays().stream().anyMatch(play ->
                play.role().equals(role.getName()) && !play.providerDomain().equals(domain.getName()))) return null;
        var player = SharedPlayerBinding.player(domain, role);
        var table = table(player.getName());
        if (table == null) return null;
        var mapping = SharedPlayerBinding.resolve(domain, player, role);
        if (mapping == null || mapping.projection() != null)
            throw unsupported("role lookup with a non-matching player fact on " + role.getName());
        // A role that shows only some facts of its player is read and written through the row (see TsScenarios).
        if (table.columns().stream().anyMatch(column -> !column.property().equals(mapping.fields().get(column.property()))))
            return null;
        return table;
    }

    boolean hasQuantum() {
        return tables.values().stream().anyMatch(Table::hasQuantum);
    }

    List<String> keys(String model) {
        var table = table(model);
        return table == null ? null : table.keys().stream().map(Column::property).toList();
    }

    String schema(boolean includeJournal) {
        var ddl = new StringBuilder();
        for (Table table : tables.values()) ddl.append(tableDdl(table));
        ddl.append(members.ddl());
        if (includeJournal) {
            ddl.append(JOURNAL);
        }
        return ddl.toString();
    }

    /** The tables for a {@link TargetEmitExtension}; Community output does not depend on it. */
    List<TargetEmitExtension.Table> manifest() {
        var result = new ArrayList<TargetEmitExtension.Table>();
        for (Table table : tables.values()) {
            var quantum = new ArrayList<TargetEmitExtension.QuantumColumn>();
            for (var column : table.columns())
                if (column.field().isQuantum())
                    quantum.add(new TargetEmitExtension.QuantumColumn(table.model().getName() + "." + column.property(),
                            column.name(), storedType(table, column)));
            result.add(new TargetEmitExtension.Table(domain.getName(), table.name(), table.model().getName(), "",
                    table.keys().stream().map(Column::name).toList(), List.copyOf(quantum), tableDdl(table)));
        }
        return result;
    }

    private static final String JOURNAL = """
            CREATE TABLE "SPP_TRANSFER_JOURNAL" (
              "ID" BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
              "SOURCE_ATTRIBUTE" VARCHAR NOT NULL,
              "SOURCE_KEY" VARCHAR NOT NULL,
              "DESTINATION_ATTRIBUTE" VARCHAR NOT NULL,
              "DESTINATION_KEY" VARCHAR NOT NULL,
              "AMOUNT" DECIMAL NOT NULL
            );
            """;

    private String tableDdl(Table table) {
        var ddl = new StringBuilder();
        {
            var columns = new ArrayList<>(table.columns().stream().map(column -> "  " + column.name() + " "
                    + storedType(table, column) + (column.field().isQuantum() ? " DEFAULT 0" : "") + (column.required() || table.keys().contains(column) ? " NOT NULL" : "")).toList());
            for (var column : table.columns()) {
                if (!boundedEncodedText(table, column)) continue;
                String length = "CHAR_LENGTH(REPLACE(REPLACE(" + column.name() + ", '\uE0010', 'x'), '\uE0011', 'x'))";
                columns.add("  CHECK (" + length + " <= " + textLength(column) + ")");
            }
            if (table.performer() != null) columns.add("  " + table.performer().column() + " TEXT");
            // Row version: the default concurrency control; every update is `spp_version = spp_version + 1 where ... and spp_version = ?`.
            if (versioned(table)) columns.add("  spp_version BIGINT NOT NULL DEFAULT 0");
            columns.add("  PRIMARY KEY (" + table.keys().stream().map(Column::name).collect(Collectors.joining(", ")) + ")");
            ddl.append("CREATE TABLE ").append(table.name()).append(" (\n")
                    .append(String.join(",\n", columns)).append("\n);\n\n");
            if (table.relationships() != null)
                ddl.append("CREATE TABLE ").append(table.relationships().table()).append(" (\n")
                        .append("  role_type VARCHAR(255) NOT NULL,\n  role_id VARCHAR(2048) NOT NULL,\n")
                        .append("  performer_type VARCHAR(255) NOT NULL,\n  performer_key TEXT NOT NULL,\n")
                        .append("  PRIMARY KEY (role_type, role_id, performer_type)\n);\n\n");
            for (var index : table.indexes()) {
                ddl.append(index.unique() ? "CREATE UNIQUE INDEX " : "CREATE INDEX ").append(index.name())
                        .append(" ON ").append(table.name()).append(" (").append(String.join(", ", index.columns()))
                        .append(");\n");
            }
        }
        return ddl.toString();
    }

    java.util.stream.Stream<Table> mappedTables() { return tables.values().stream(); }

    List<String> relationNames() {
        var names = new ArrayList<String>();
        for (var table : tables.values()) {
            names.add(table.name());
            if (table.relationships() != null) names.add(table.relationships().table());
            table.indexes().forEach(index -> names.add(index.name()));
        }
        names.addAll(members.relations());
        return names;
    }

    String databaseColumns() {
        var database = new StringBuilder();
        for (var table : tables.values()) {
            database.append("  ").append(table.name()).append(": {\n");
            for (var column : table.columns()) {
                boolean required = column.required() || table.keys().contains(column);
                database.append("    ").append(column.name()).append(": ").append(sqlType(column))
                        .append(required ? ";\n" : " | null;\n");
            }
            if (table.performer() != null)
                database.append("    ").append(table.performer().column()).append(": string | null;\n");
            if (versioned(table)) database.append("    spp_version: import('kysely').Generated<string>;\n");
            database.append("  };\n");
            if (table.relationships() != null)
                database.append("  ").append(table.relationships().table()).append(": {\n")
                        .append("    role_type: string;\n    role_id: string;\n")
                        .append("    performer_type: string;\n    performer_key: string;\n  };\n");
        }
        return database.toString();
    }

    void emit(TsNestEmitter project) throws IOException, CompilationException {
        members.emit(project);
        var barrel = new StringBuilder("export type { Database } from './storage/database';\n");
        project.write("src/storage/database.ts", project.namespaced()
                ? "export type { Database } from '../../../repository';\n"
                : "export interface Database {\n" + databaseColumns() + "}\n");
        for (var table : tables.values()) {
            String modelName = table.model().getName();
            String file = "storage/" + modelName;
            var body = new StringBuilder("""
                    import { sql, type Kysely, type Selectable } from 'kysely';
                    import { randomUUID } from 'node:crypto';
                    import { decimal, type Decimal } from '../decimal';
                    import { writeDateColumn } from '../dates';
                    import * as model from '../model';
                    import { Rejection } from '../problem';
                    import { canonicalBlank, decodeStoredText, encodeStoredText } from '../text';
                    import { confirmIdentity, readStoredJson, rememberStorageIdentity, rememberStorageRevision, storageIdentity, storageRevision, writeStoredJson } from '../wire';
                    import type { Database } from './database';
                    import { required, storageError } from './errors';

                    """);
            body.insert(0, instantImport(domain, "../"));
            if (table.columns().stream().anyMatch(column -> snapshot(column) && reachesCycle(column)))
                body.insert(body.indexOf("import type { Database }"), "import { requireAcyclic } from '../cycles';\n");
            emitTable(body, table);
            project.write("src/" + file + ".ts", body.toString());
            barrel.append("export * from './").append(file).append("';\n");
        }
        project.write("src/repository.ts", barrel.toString());
        project.write("src/storage/errors.ts", """
                import { Rejection } from '../problem';

                export function required<T>(value: T | null): T {
                  if (value === null) throw new Rejection('INVALID_REQUEST');
                  return value;
                }

                // Other constraint failures (CHECK, NOT NULL, value too long, numeric value out of range at the
                // database: 22003) are no business rejection: they stay unclassified and answer 500 INTERNAL_ERROR,
                // as on native and Spring. Only an overflow of the declared precision is the caller's rejection
                // (decimal.ts, before the write).
                export function storageError(error: unknown): never {
                  if (typeof error === 'object' && error !== null && 'code' in error) {
                    if (error.code === '23505') throw new Rejection('PERSISTENCE_ALREADY_EXISTS');
                  }
                  throw error;
                }
                """);
    }

    private void emitTable(StringBuilder ts, Table table) throws CompilationException {
        var sharedMembers = TsMembers.of(table.model());
        if (!sharedMembers.isEmpty()) ts.insert(0, "import * as members from '../member-views';\n");
        var owner = table.column(SpringDomainEmitter.OWNER_PROPERTY);
        if (owner != null) ts.insert(0, "import { memberOwner, rememberMemberOwner } from '../member-transactions';\n");
        boolean storedMember = members != null && members.globalElement(table.model().getName());
        if (storedMember) ts.insert(0, "import { rememberStoredMember } from '../member-transactions';\n");
        boolean linked = table.relationships() != null;
        // A quantum write advances the PostgreSQL row revision inside the current transaction.
        boolean revision = !table.hasQuantum();
        String revisionKey = revision ? storageKey(table) : null;
        String model = table.model().getName();
        var versions = table.ordinary().stream()
                .filter(column -> versionPaths.getOrDefault(model, Set.of()).contains(column.property())).toList();
        String versionColumns = versions.stream().map(Column::name).collect(Collectors.joining(", "));
        String revisionFacts = versions.isEmpty() ? "" : ", versions: { " + versions.stream()
                .map(column -> column.name() + ": row[" + column.name() + "]").collect(Collectors.joining(", ")) + " }";
        String returningRevision = revision ? ".returning(sql<string>`" + revisionExpression(table) + "`.as('sppRevision'))"
                + (versions.isEmpty() ? "" : ".returning([" + versionColumns + "])") : "";
        String argument = "(db: Kysely<Database>, value: model." + model;
        ts.append("export async function find").append(model).append(argument).append(", lock = false) {\n");
        ts.append("  confirmIdentity(value, false);\n");
        if (revision) ts.append("  rememberStorageRevision(value, null);\n");
        var missingKeys = new ArrayList<String>();
        for (var key : table.keys())
            missingKeys.add("(" + keyValue(table, key, fact("value", key.property())) + ") === null");
        ts.append("  if (").append(String.join(" || ", missingKeys)).append(") return false;\n");
        ts.append("  const query = db.selectFrom(").append(table.name()).append(").selectAll()").append(selectInstants(table)).append("\n");
        if (revision) ts.append("    ").append(selectRevision(table)).append("\n");
        ts.append(where(table)).append(";\n")
                .append("  const row = await (lock ? query.forUpdate() : query).executeTakeFirst();\n");
        if (!sharedMembers.isEmpty()) {
            ts.append("  if (!row) {\n");
            TsMembers.emitLoads(ts, "    ", "members", sharedMembers, "db", "value");
            ts.append("    return false;\n  }\n");
        } else ts.append("  if (!row) return false;\n");
        ts.append("  hydrate").append(model).append("(value, row);\n");
        if (linked) ts.append("  await readPerformers(db, value, row[").append(table.key().name()).append("]);\n");
        TsMembers.emitLoads(ts, "  ", "members", sharedMembers, "db", "value");
        ts.append("  confirmIdentity(value, true);\n")
                .append("  return true;\n}\n\n")
                .append("export function hydrate").append(model).append("(value: model.").append(model)
                .append(", row: Selectable<Database[").append(table.name()).append("]>")
                .append(revision ? " & { sppRevision?: string }" : "").append(") {\n");
        hydrateFacts(ts, "value", table.model(), "", table);
        // An owner-scoped member row: the array instance it is stored under is technical state, not a model fact.
        if (owner != null) ts.append("  rememberMemberOwner(value, row[").append(owner.name()).append("]);\n");
        // A member with a system-wide key read from its row is the stored member (the collision check of a system-wide key).
        if (storedMember) ts.append("  rememberStoredMember(value);\n");
        if (linked) ts.append("  rememberStorageIdentity(value, row[").append(table.key().name()).append("]);\n");
        if (revision) ts.append("  rememberStorageRevision(value, row.sppRevision === undefined ? null : { key: ")
                .append(revisionKey).append(", revision: row.sppRevision").append(revisionFacts).append(" });\n");
        ts.append("}\n\n");

        // Only owners need to distinguish an upsert insert from a hit. A stored member with ordinary
        // columns still reports whether insertIfAbsent inserted its row.
        boolean reportUpsert = !sharedMembers.isEmpty() && !linked;
        boolean reports = reportUpsert || storedMember && !table.ordinary().isEmpty() && !linked;
        if (detached.contains(model)) {
            ts.append("export function insertValues").append(model).append("(value: model.").append(model).append(") {\n");
            insertValues(ts, table);
            ts.append("    return values;\n}\n\n");
        }
        ts.append("export async function insert").append(model).append(argument)
                .append(", mode: 'insert' | 'insertIfAbsent' | 'upsert' = 'insert')").append(reports ? ": Promise<boolean>" : "").append(" {\n")
                .append(reports ? "  let inserted = true;\n" : "")
                .append("  try {\n");
        if (linked) {
            ts.append("    if (mode !== 'insert') throw new Rejection('PERSISTENCE_RELATIONSHIP_INSERT_REQUIRED');\n")
                    .append("    const id = storageIdentity(value) ?? randomUUID();\n")
                    .append("    rememberStorageIdentity(value, id);\n");
        }
        if (detached.contains(model)) {
            ts.append("    const values = insertValues").append(model).append("(value);\n");
        } else {
            insertValues(ts, table);
        }
        ts.append("    const query = db.insertInto(").append(table.name()).append(").values(values);\n");
        // A linked table accepts only a plain insert (guard above), so mode is already narrowed to 'insert':
        // comparing it with 'upsert' or 'insertIfAbsent' again is TS2367 under strict tsc.
        if (linked) ts.append("    {\n      const insert = query;\n");
        else ts.append("    if (mode !== 'upsert') {\n")
                .append("      const insert = mode === 'insertIfAbsent' ? query.onConflict((conflict) => conflict.doNothing()) : query;\n");
        if (revision) {
            // A skipped insert keeps any earlier read baseline. A new row starts its own baseline.
            ts.append("      const row = await insert").append(returningRevision).append(".executeTakeFirst();\n")
                    .append("      if (row) {\n")
                    .append("        rememberStorageRevision(value, { key: ").append(revisionKey)
                    .append(", revision: row.sppRevision").append(revisionFacts).append(" });\n      }\n");
            if (reports) ts.append("      inserted = row !== undefined;\n");
        } else if (reports) ts.append("      inserted = (await insert.execute()).some((result) => result.numInsertedOrUpdatedRows !== undefined && result.numInsertedOrUpdatedRows > 0n);\n");
        else ts.append("      await insert.execute();\n");
        ts.append("    }\n");
        var ordinary = table.ordinary();
        if (linked) {
            // no upsert branch: the guard above already rejected every other mode
        } else if (ordinary.isEmpty() && table.performer() == null) {
            ts.append(reportUpsert ? "    else inserted = (await query" : "    else await query")
                    .append(".onConflict((conflict) => conflict.columns([")
                    .append(table.keys().stream().map(Column::name).collect(Collectors.joining(", ")))
                    .append("]).doNothing()).execute()")
                    .append(reportUpsert ? ").some((result) => result.numInsertedOrUpdatedRows !== undefined && result.numInsertedOrUpdatedRows > 0n);\n" : ";\n");
        } else {
            if (reportUpsert)
                // Same statement: (xmax = 0) is true only for a row this statement inserted. It reads the PostgreSQL row
                // header, an implementation detail the PostgreSQL documentation does not promise; a partitioned table
                // refuses it ("cannot retrieve a system column in this context"), so this table must not be partitioned.
                ts.append("    // (xmax = 0): the row was inserted by this statement (PostgreSQL row header, not a documented\n")
                        .append("    // guarantee); not supported on a partitioned table, which refuses the system column.\n");
            ts.append(reportUpsert ? "    else inserted = (await query" : "    else await query")
                    .append(".onConflict((conflict) => conflict.columns([")
                    .append(table.keys().stream().map(Column::name).collect(Collectors.joining(", ")))
                    .append("]).doUpdateSet({\n");
            for (var column : ordinary)
                ts.append("      ").append(column.name()).append(": values[").append(column.name()).append("],\n");
            if (table.performer() != null)
                ts.append("      ").append(table.performer().column()).append(": values[")
                        .append(table.performer().column()).append("],\n");
            ts.append(reportUpsert ? "    })).returning(sql<boolean>`(xmax = 0)`.as('inserted')).executeTakeFirstOrThrow()).inserted;\n"
                    : "    })).execute();\n");
        }
        if (linked) ts.append("    await insertPerformers(db, value, id);\n");
        if (reports) ts.append("    return inserted;\n");
        ts.append("  } catch (error) {\n    storageError(error);\n  }\n}\n\n");

        if (!ordinary.isEmpty() || table.performer() != null) {
            boolean compare = revision && !versions.isEmpty();
            ts.append("export async function update").append(model).append(argument);
            if (compare) ts.append(", version?: { column: ")
                    .append(versions.stream().map(Column::name).collect(Collectors.joining(" | ")))
                    .append("; expected: string; next?: Decimal }");
            ts.append(") {\n")
                    .append("  try {\n");
            writeKeys(ts, table);
            ts.append("    const query = db.updateTable(").append(table.name()).append(").set({\n");
            for (var column : ordinary) {
                ts.append("      ").append(column.name()).append(": ");
                if (compare && versions.contains(column))
                    ts.append("version?.column === ").append(column.name()).append(" && version.next !== undefined ? ")
                            .append(encodeValue(table, column, "version.next", false)).append(" : ");
                ts.append(encode(table, column, column.required())).append(",\n");
            }
            if (table.performer() != null)
                ts.append("      ").append(table.performer().column()).append(": ").append(performerJson(table))
                        .append("(value.").append(table.performer().property()).append("),\n");
            if (revision && versioned(table)) ts.append("      spp_version: sql<string>`spp_version + 1`,\n");
            ts.append("    })\n").append(where(table)).append(";\n");
            if (revision) {
                emitRevisionCheck(ts, revisionKey, revisionExpression(table));
                if (compare) ts.append("    const guarded = version === undefined ? checked : checked.where(sql<boolean>`${sql.ref(version.column)} = ${version.expected}`);\n");
                ts.append("    const row = await ").append(compare ? "guarded" : "checked").append(returningRevision)
                        .append(".executeTakeFirst();\n")
                        .append(missedWrite(table, "!row", compare))
                        .append("    rememberStorageRevision(value, { key, revision: row.sppRevision")
                        .append(revisionFacts).append(" });\n");
            }
            else ts.append("    const result = await query.executeTakeFirst();\n")
                    .append("    if (result.numUpdatedRows !== 1n) throw new Rejection('PERSISTENCE_NOT_FOUND');\n");
            if (linked) ts.append("    const id = required(storageIdentity(value));\n")
                    .append("    await deletePerformers(db, id);\n    await insertPerformers(db, value, id);\n");
            ts.append("  } catch (error) {\n    storageError(error);\n  }\n}\n\n");
        }
        ts.append("export async function delete").append(model).append(argument).append(") {\n")
                .append("  const query = db.deleteFrom(").append(table.name()).append(")\n")
                .append(where(table)).append(";\n");
        if (revision) {
            emitRevisionCheck(ts, revisionKey, revisionExpression(table));
            ts.append("  const result = await checked.executeTakeFirst();\n")
                    .append(missedWrite(table, "result.numDeletedRows !== 1n", false))
                    .append("  rememberStorageRevision(value, null);\n");
        }
        else ts.append("  const result = await query.executeTakeFirst();\n")
                .append("  if (result.numDeletedRows !== 1n) throw new Rejection('PERSISTENCE_NOT_FOUND');\n");
        if (linked) ts.append("  await deletePerformers(db, required(storageIdentity(value)));\n");
        ts.append("}\n");
        if (linked) emitPerformers(ts, table, argument);
    }

    /** A failed revision guard can mean a concurrent deletion. Only a surviving row warrants a retry. */
    private String missedWrite(Table table, String missed, boolean compare) throws CompilationException {
        return "    if (" + missed + ") {\n"
                + "      const stale = (previous !== null" + (compare ? " || version !== undefined" : "") + ") && await db.selectFrom("
                + table.name() + ").select(" + table.keys().getFirst().name() + ")\n"
                + where(table).indent(4).stripTrailing() + ".executeTakeFirst();\n"
                + "      throw new Rejection(stale ? 'PERSISTENCE_VERSION_CONFLICT' : 'PERSISTENCE_NOT_FOUND');\n"
                + "    }\n";
    }

    private static void emitPerformers(StringBuilder ts, Table table, String argument) {
        String relation = table.relationships().table();
        String role = quote(table.model().getName());
        ts.append("\nasync function readPerformers").append(argument).append(", id: string) {\n")
                .append("  const links = await db.selectFrom(").append(relation).append(").selectAll()\n")
                .append("    .where('role_type', '=', ").append(role).append(").where('role_id', '=', id).execute();\n");
        for (var link : table.relationships().links()) {
            String local = "$link_" + link.property();
            ts.append("  const ").append(local).append(" = links.find((link) => link.performer_type === ").append(quote(link.slot()))
                    .append(");\n  value.").append(link.property()).append(" = ").append(local)
                    .append(" ? model.read").append(link.type()).append("({ ").append(link.key()).append(": ")
                    .append(local).append(".performer_key }) : null;\n");
        }
        ts.append("}\n\nasync function insertPerformers").append(argument).append(", id: string) {\n");
        for (var link : table.relationships().links()) {
            String local = "$key_" + link.property();
            ts.append("  const ").append(local).append(" = value.").append(link.property()).append("?.")
                    .append(link.key()).append(";\n  if (").append(local).append(" != null) await db.insertInto(")
                    .append(relation).append(").values({ role_type: ").append(role).append(", role_id: id, performer_type: ")
                    .append(quote(link.slot())).append(", performer_key: ").append(local).append(" }).execute();\n");
        }
        ts.append("}\n\nasync function deletePerformers(db: Kysely<Database>, id: string) {\n")
                .append("  await db.deleteFrom(").append(relation).append(").where('role_type', '=', ").append(role)
                .append(").where('role_id', '=', id).execute();\n}\n");
    }

    private void insertValues(StringBuilder ts, Table table) throws CompilationException {
        writeKeys(ts, table);
        ts.append("    const values = {\n");
        for (var column : table.columns()) {
            boolean required = column.required() || table.keys().contains(column);
            ts.append("      ").append(column.name()).append(": ").append(encode(table, column, required)).append(",\n");
        }
        if (table.performer() != null)
            ts.append("      ").append(table.performer().column()).append(": ").append(performerJson(table))
                    .append("(value.").append(table.performer().property()).append("),\n");
        ts.append("    };\n");
    }

    private void writeKeys(StringBuilder ts, Table table) throws CompilationException {
        for (var key : table.keys()) {
            if (blankKey(table, key) == null) continue;
            String property = "value." + key.property();
            int last = property.lastIndexOf('.');
            if (key.property().contains(".")) {
                String parent = property.substring(0, last).replace(".", "?.");
                ts.append("    if (").append(parent).append(" != null) ");
            } else ts.append("    ");
            ts.append(property.replace(".", "!.")).append(" = ")
                    .append(keyValue(table, key, fact("value", key.property()))).append(";\n");
        }
    }

    BlankPolicy blankKey(Table table, Column column) {
        return BlankPolicy.declaredKey(domain, table.model().getName(), column.property());
    }

    String keyValue(Table table, Column column, String value) throws CompilationException {
        var policy = blankKey(table, column);
        return policy == null ? value : "canonicalBlank(" + value + ", " + TsBlank.flags(policy) + ", "
                + TsBlank.write(policy, column.field()) + ")";
    }

    private static void emitRevisionCheck(StringBuilder ts, String key, String revisionExpression) {
        ts.append("    const key = ").append(key).append(";\n")
                .append("""
                        const previous = storageRevision(value);
                        if (previous !== null && previous.key !== key) throw new Rejection('PERSISTENCE_READ_REVISION_REQUIRED');
                        const checked = previous === null ? query : query.where(sql<string>`%s`, '=', previous.revision);
                        """.formatted(revisionExpression));
    }

    private String storageKey(Table table) throws CompilationException {
        var fields = new ArrayList<String>();
        fields.add(table.name());
        for (var field : table.keys()) fields.add(encodedKey(table, field));
        return "JSON.stringify([" + String.join(", ", fields) + "])";
    }

    private String encodedKey(Table table, Column key) throws CompilationException {
        String value = keyValue(table, key, fact("value", key.property()));
        return encodeValue(table, key, "required(" + value + ")", false);
    }

    private String where(Table table) throws CompilationException {
        var predicates = new ArrayList<String>();
        for (var key : table.keys()) {
            predicates.add("    .where(" + key.name() + ", '=', " + encodedKey(table, key) + ")");
        }
        return String.join("\n", predicates);
    }

    private static String sqlType(Column column) {
        if (column.type().equals("INTEGER")) return "number";
        if (column.type().equals("BOOLEAN")) return "boolean";
        return "string";
    }

    private static boolean boundedEncodedText(Table table, Column column) {
        return encodesJdbcText(table, column) && column.type().startsWith("VARCHAR(");
    }

    private static int textLength(Column column) {
        return Integer.parseInt(column.type().substring(8, column.type().length() - 1));
    }

    private static String storedType(Table table, Column column) {
        return boundedEncodedText(table, column) ? "VARCHAR(" + Math.multiplyExact(textLength(column), 2) + ")" : column.type();
    }

    static String decodeColumn(Table table, Column column, String row) {
        String read = row + "[" + column.name() + "]";
        if (instant(column)) return "readInstantColumn((" + row + " as unknown as Record<string, unknown>)[" + instantAlias(column) + "])";
        if (encodesJdbcText(table, column)) return "decodeStoredText(" + read + ")";
        if (snapshot(column)) {
            if (!(column.field().getType() instanceof SppClass participant && participant.getType() != null))
                return read + " === null ? [] : readStoredJson(" + read + ", (input) => "
                        + decodeScalarArray(column.field()) + ")";
            String decode = "model.read" + column.field().getType().getName();
            if (column.field().getArrayDimension() == 1)
                return read + " === null ? [] : readStoredJson(" + read + ", (input) => model.inputList(input, " + decode + "))";
            return read + " === null ? null : readStoredJson(" + read + ", " + decode + ")";
        }
        if (numeric(column.field())) return (column.field().isNullableNumeric() ? read + " === null ? null : " : "")
                + "decimal(" + read + ")";
        if (column.field().getType() instanceof SppEnum enumeration)
            return "model.read" + enumeration.getName() + "(" + read + ")";
        return read;
    }

    static String encodeValue(Table table, Column column, String value, boolean nullable) {
        if (encodesJdbcText(table, column)) return "encodeStoredText(" + value + ")";
        if (snapshot(column)) return (instantsInside(column.field(), new java.util.HashSet<>()) ? "writeStoredInstantJson(" : "writeStoredJson(") + value + ")";
        if (instant(column)) return "writeInstantColumn(" + value + ")" + (nullable ? "" : "!");
        if (column.type().equals("DATE"))
            return "writeDateColumn(" + value + ")" + (nullable ? "" : "!");
        if (!numeric(column.field())) return value;
        String conversion = column.type().equals("INTEGER") ? "toNumber()" : "toString()";
        return value + (nullable ? "?." + conversion + " ?? null" : "." + conversion);
    }

    /** A stored participant snapshot, or a stored array of scalar facts: both live in one TEXT column as JSON. */
    /** A stored column whose model can reach a reference cycle: refused inside the transaction when it holds one. */
    private static boolean reachesCycle(Column column) {
        return column.field().getType() instanceof SppClass model && model.getType() != null
                && com.servpp.generator.openapi.OpenApiGenerator.reachesReferenceCycle(model);
    }

    private static boolean snapshot(Column column) {
        return "TEXT".equals(column.type()) && (column.field().getType() instanceof SppClass model && model.getType() != null
                || column.field().isStoredArray());
    }

    private static String decodeScalarArray(SppField field) {
        try {
            return decode(field, "input", "model.");
        } catch (CompilationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static String fact(String target, String property) {
        if ("sppStorageIdentity".equals(property)) return "storageIdentity(" + target + ")";
        if (SpringDomainEmitter.OWNER_PROPERTY.equals(property)) return "memberOwner(" + target + ")";
        if (!property.contains(".")) return target + "." + property;
        return "(" + target + "." + property.replace(".", "?.") + " ?? null)";
    }

    private static void hydrateFacts(StringBuilder ts, String owner, SppClass model, String prefix, Table table) {
        for (var field : model.getSppFieldList()) {
            String path = prefix + field.getName();
            String target = owner + "." + field.getName();
            var column = table.column(path);
            if (column != null) {
                ts.append("  ").append(target).append(" = ").append(decodeColumn(table, column, "row")).append(";\n");
            } else if (field.getType() instanceof SppClass nested && nested.getType() != null && field.getArrayDimension() == 0) {
                var members = table.columns().stream().filter(part -> part.property().startsWith(path + ".")).toList();
                if (members.isEmpty()) continue;
                var inline = table.performer();
                String defaultValue = "model.read" + nested.getName() + "({})";
                if (inline != null && path.equals(inline.property())) {
                    String stored = "row[" + inline.column() + "]";
                    ts.append("  ").append(target).append(" = ").append(stored).append(" === null ? ").append(defaultValue)
                            .append(" : model.read").append(nested.getName()).append("(JSON.parse(").append(stored).append("));\n");
                    hydrateFacts(ts, target, nested, path + ".", table);
                } else {
                    String present = members.stream().map(part -> "row[" + part.name() + "] !== null")
                            .collect(Collectors.joining(" || "));
                    ts.append("  if (").append(present).append(") {\n    ").append(target).append(" = ")
                            .append(defaultValue).append(";\n");
                    var contents = new StringBuilder();
                    hydrateFacts(contents, target, nested, path + ".", table);
                    ts.append(contents.toString().indent(2)).append("  } else ").append(target).append(" = null;\n");
                }
            }
        }
    }

    private static String encode(Table table, Column column, boolean required) {
        String value = fact("value", column.property());
        if (column.field().isQuantum()) return encodeValue(table, column, "(" + value + " ?? decimal('0'))", false);
        if (required) value = "required(" + value + ")";
        // A stored participant is a tree: one whose facts refer back to an object on their path is refused.
        if (snapshot(column) && reachesCycle(column)) value = "requireAcyclic(" + value + ")";
        return encodeValue(table, column, value, !required);
    }
}
