package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.BlankPolicy;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.TsNestEmitter.*;
import static com.servpp.sdk.basic.TsExpressions.numeric;
import com.servpp.sdk.basic.SpringDomainEmitter.Column;
import com.servpp.sdk.basic.SpringDomainEmitter.Table;

final class TsRepository {
    private final SppDomain domain;
    private final Map<String, Table> tables = new LinkedHashMap<>();

    TsRepository(SppDomain domain) throws CompilationException {
        this.domain = domain;
        var storage = new SpringDomainEmitter(null, domain, "spp");
        var names = new HashSet<String>();
        for (var app : new TreeMap<>(domain.getRuleBlock().getAllTables()).values()) {
            if (app.getPrimaryKeys().isEmpty() || app.getPerformerTable() != null
                    || !app.getForeignKeys().isEmpty())
                throw unsupported("non-scalar storage on " + app.getName());
            Table table = storage.table(app);
            if (!names.add(table.name()) || tables.putIfAbsent(table.model().getName(), table) != null)
                throw unsupported("multiple bindings for " + table.name());
            if (table.columns().stream().anyMatch(column ->
                    column.property().contains(".") || table.model().getField(column.property()) == null
                            || column.field().getType() instanceof SppClass model && model.getType() != null))
                throw unsupported("non-scalar columns on " + table.name());
        }
        if (hasQuantum() && tables.values().stream().anyMatch(table -> table.name().equals("\"SPP_TRANSFER_JOURNAL\"")))
            throw unsupported("reserved transfer journal table");
        if (TsRequests.needed(domain) && names.contains("\"SPP_REQUEST_OUTCOMES\""))
            throw unsupported("reserved request outcomes table");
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
        var player = SharedPlayerBinding.player(domain, role);
        var table = table(player.getName());
        if (table == null) return null;
        var mapping = SharedPlayerBinding.resolve(domain, player, role);
        if (mapping == null || mapping.projection() != null || table.keys().size() != 1
                || table.columns().stream().anyMatch(column ->
                        !column.property().equals(mapping.fields().get(column.property()))))
            throw unsupported("role lookup with a non-matching player fact on " + role.getName());
        return table;
    }

    boolean hasQuantum() {
        return tables.values().stream().anyMatch(Table::hasQuantum);
    }

    List<String> keys(String model) {
        var table = table(model);
        return table == null ? null : table.keys().stream().map(Column::property).toList();
    }

    String schema() {
        var ddl = new StringBuilder();
        for (Table table : tables.values()) {
            var columns = new ArrayList<>(table.columns().stream().map(column -> "  " + column.name() + " "
                    + column.type() + (column.field().isQuantum() ? " DEFAULT 0" : "") + (column.required() || table.keys().contains(column) ? " NOT NULL" : "")).toList());
            columns.add("  PRIMARY KEY (" + table.keys().stream().map(Column::name).collect(Collectors.joining(", ")) + ")");
            ddl.append("CREATE TABLE ").append(table.name()).append(" (\n")
                    .append(String.join(",\n", columns)).append("\n);\n\n");
            for (var index : table.indexes()) {
                ddl.append(index.unique() ? "CREATE UNIQUE INDEX " : "CREATE INDEX ").append(index.name())
                        .append(" ON ").append(table.name()).append(" (").append(String.join(", ", index.columns()))
                        .append(");\n");
            }
        }
        if (hasQuantum()) {
            ddl.append("""
                    CREATE TABLE "SPP_TRANSFER_JOURNAL" (
                      "ID" BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                      "SOURCE_ATTRIBUTE" VARCHAR NOT NULL,
                      "SOURCE_KEY" VARCHAR NOT NULL,
                      "DESTINATION_ATTRIBUTE" VARCHAR NOT NULL,
                      "DESTINATION_KEY" VARCHAR NOT NULL,
                      "AMOUNT" DECIMAL NOT NULL
                    );
                    """);
        }
        return ddl.toString();
    }

    void emit(TsNestEmitter project) throws IOException, CompilationException {
        var database = new StringBuilder("export interface Database {\n");
        var barrel = new StringBuilder("export type { Database } from './storage/database';\n");
        for (var table : tables.values()) {
            database.append("  ").append(table.name()).append(": {\n");
            for (var column : table.columns()) {
                boolean required = column.required() || table.keys().contains(column);
                database.append("    ").append(column.name()).append(": ").append(sqlType(column))
                        .append(required ? ";\n" : " | null;\n");
            }
            database.append("  };\n");
        }
        project.write("src/storage/database.ts", database.append("}\n").toString());
        for (var table : tables.values()) {
            String modelName = table.model().getName();
            String file = "storage/" + modelName;
            var body = new StringBuilder("""
                    import type { Kysely } from 'kysely';
                    import { decimal } from '../decimal';
                    import { writeDateColumn } from '../dates';
                    import type * as model from '../model';
                    import { Rejection } from '../problem';
                    import { canonicalBlank } from '../text';
                    import type { Database } from './database';
                    import { required, storageError } from './errors';

                    """);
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

                export function storageError(error: unknown): never {
                  if (typeof error === 'object' && error !== null && 'code' in error) {
                    if (error.code === '23505') throw new Rejection('PERSISTENCE_ALREADY_EXISTS');
                    if (error.code === '22003') throw new Rejection('QUANTUM_AMOUNT_ARITHMETIC');
                    if (error.code === '23502' || error.code === '22001') throw new Rejection('INVALID_REQUEST');
                  }
                  throw error;
                }
                """);
    }

    private void emitTable(StringBuilder ts, Table table) throws CompilationException {
        String model = table.model().getName();
        String argument = "(db: Kysely<Database>, value: model." + model;
        ts.append("export async function find").append(model).append(argument).append(", lock = false) {\n");
        var missingKeys = new ArrayList<String>();
        for (var key : table.keys()) missingKeys.add(keyValue(table, key, "value." + key.property()) + " === null");
        ts.append("  if (").append(String.join(" || ", missingKeys)).append(") return false;\n");
        ts.append("  const query = db.selectFrom(").append(table.name()).append(").selectAll()\n")
                .append(where(table)).append(";\n")
                .append("  const row = await (lock ? query.forUpdate() : query).executeTakeFirst();\n")
                .append("  if (!row) return false;\n");
        ts.append("  hydrate").append(model).append("(value, row);\n")
                .append("  return true;\n}\n\n")
                .append("export function hydrate").append(model).append("(value: model.").append(model)
                .append(", row: Database[").append(table.name()).append("]) {\n");
        for (var column : table.columns()) {
            ts.append("  value.").append(column.property()).append(" = ").append(decodeColumn(column, "row")).append(";\n");
        }
        ts.append("}\n\n");

        ts.append("export async function insert").append(model).append(argument).append(") {\n")
                .append("  try {\n");
        writeKeys(ts, table);
        ts.append("    await db.insertInto(").append(table.name()).append(").values({\n");
        for (var column : table.columns()) {
            boolean required = column.required() || table.keys().contains(column);
            ts.append("      ").append(column.name()).append(": ").append(encode(column, required)).append(",\n");
        }
        ts.append("    }).execute();\n  } catch (error) {\n    storageError(error);\n  }\n}\n\n");

        var ordinary = table.ordinary();
        if (!ordinary.isEmpty()) {
            ts.append("export async function update").append(model).append(argument).append(") {\n")
                    .append("  try {\n");
            writeKeys(ts, table);
            ts.append("    const result = await db.updateTable(").append(table.name()).append(").set({\n");
            for (var column : ordinary)
                ts.append("      ").append(column.name()).append(": ").append(encode(column, column.required())).append(",\n");
            ts.append("    })\n").append(where(table)).append(".executeTakeFirst();\n")
                    .append("    if (result.numUpdatedRows !== 1n) throw new Rejection('PERSISTENCE_NOT_FOUND');\n")
                    .append("  } catch (error) {\n    storageError(error);\n  }\n}\n\n");
        }
        ts.append("export async function delete").append(model).append(argument).append(") {\n")
                .append("  const result = await db.deleteFrom(").append(table.name()).append(")\n")
                .append(where(table)).append(".executeTakeFirst();\n")
                .append("  if (result.numDeletedRows !== 1n) throw new Rejection('PERSISTENCE_NOT_FOUND');\n}\n\n");
    }

    private void writeKeys(StringBuilder ts, Table table) throws CompilationException {
        for (var key : table.keys()) {
            if (blankKey(table, key) == null) continue;
            String property = "value." + key.property();
            ts.append("    ").append(property).append(" = ").append(keyValue(table, key, property)).append(";\n");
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

    private String where(Table table) throws CompilationException {
        var predicates = new ArrayList<String>();
        for (var key : table.keys()) {
            String value = keyValue(table, key, "value." + key.property());
            predicates.add("    .where(" + key.name() + ", '=', " + encodeValue(key, "required(" + value + ")", false) + ")");
        }
        return String.join("\n", predicates);
    }

    private static String sqlType(Column column) {
        if (column.type().equals("INTEGER")) return "number";
        if (column.type().equals("BOOLEAN")) return "boolean";
        return "string";
    }

    static String decodeColumn(Column column, String row) {
        String read = row + "[" + column.name() + "]";
        if (numeric(column.field())) return read + " === null ? null : decimal(" + read + ")";
        if (column.field().getType() instanceof SppEnum enumeration)
            return read + " as model." + enumeration.getName() + " | null";
        return read;
    }

    static String encodeValue(Column column, String value, boolean nullable) {
        if (column.type().equals("DATE"))
            return "writeDateColumn(" + value + ")" + (nullable ? "" : "!");
        if (!numeric(column.field())) return value;
        String conversion = column.type().equals("INTEGER") ? "toNumber()" : "toString()";
        return value + (nullable ? "?." + conversion + " ?? null" : "." + conversion);
    }

    private static String encode(Column column, boolean required) {
        String value = "value." + column.property();
        if (column.field().isQuantum()) return "(" + value + " ?? decimal('0')).toString()";
        if (required) value = "required(" + value + ")";
        return encodeValue(column, value, !required);
    }
}
