package com.servpp.generator;

import static com.servpp.service.runtime.AppDdlCatalog.RoleStorage.*;

import com.servpp.service.repository.SqlIdentifiers;
import com.servpp.lang.emit.native_.RepoEmit;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.RepositoryHydrationRule;
import com.servpp.lang.models.app.RepositoryQueryPath;
import com.servpp.lang.models.app.ScopeItem;
import com.servpp.service.repository.TableOps;
import com.servpp.service.runtime.AppDdlCatalog;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * NGR S3: renders the SQL of every query of a domain at generation time. Each query rule of a service of the domain
 * becomes one {@code TableQuery} constant of the domain's generated queries class (SQL per execution variant, the shape
 * of the terms its service binder produces, the order the rows come in); the select of a table's fixed shapes is
 * rendered here too. Nothing is rendered when the program runs.
 */
final class RepositoryQueries {
    private RepositoryQueries() { }

    /** The select of one query shape of a table; {@code order} maps a column to "descending". */
    static String select(AppDdlCatalog.Table table, AppDdlCatalog catalog, List<String> conditions,
                         java.util.Map<String, Boolean> order, int limit, boolean locked) {
        var role = catalog.roleStorage().get(table.businessType());
        var projections = new ArrayList<String>();
        if (role != null && !role.performerTable().isBlank()) {
            for (var performer : role.performers())
                projections.add("(select link." + PERFORMER_KEY + " from " + identifier(role.performerTable())
                        + " link where link." + ROLE_TYPE + "=? and link." + PERFORMER_TYPE + "=? and link." + ROLE_ID + "=p."
                        + identifier(role.primaryKey()) + ") as " + identifier("link_" + performer.slot()));
        }
        var keyCasts = table.primaryKeys().stream().map(key -> "cast(p." + identifier(key) + " as varchar)").toList();
        String match = keyCasts.isEmpty() ? "1 = 0" : keyCasts.size() == 1 ? "s.object_id = " + keyCasts.get(0)
                : "s.composite_key = " + keyCasts.stream().map(key -> "replace(replace(" + key + ",'%','%25'),'|','%7C')")
                .collect(Collectors.joining(" || '|' || "));
        String orderSql = order.isEmpty() ? "" : " order by " + order.entrySet().stream()
                .map(column -> "p." + identifier(column.getKey()) + (column.getValue() ? " desc" : ""))
                .collect(Collectors.joining(", "));
        String revision = table.versioned() ? ", p." + identifier(AppDdlCatalog.Table.VERSION_COLUMN)
                : ", (select s.revision_token from " + TableOps.SNAPSHOT_TABLE + " s where s.object_type = ? and " + match + ")";
        var projected = new ArrayList<String>();
        for (var column : table.columns()) projected.add("p." + identifier(column.name()));
        return "select " + String.join(", ", projected) + (projections.isEmpty() ? "" : ", " + String.join(", ", projections))
                + revision + " from " + identifier(table.name()) + " p"
                + (conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions))
                + orderSql + (limit > 0 ? " fetch first " + limit + " rows only" : "")
                + (locked ? " for update" : "");
    }

    static String identifier(String name) {
        if (!SqlIdentifiers.simple(name)) throw new IllegalArgumentException("APP DDL name is not a safe SQL identifier: " + name);
        return SqlIdentifiers.render(name);
    }

    static LinkedHashMap<String, Boolean> keyOrder(AppDdlCatalog.Table table) {
        var order = new LinkedHashMap<String, Boolean>();
        for (String key : table.primaryKeys()) order.put(key, false);
        return order;
    }

    static void generate(SppDomain domain, java.util.Map<String, AppDdlCatalog> catalogs, File root, String base) throws IOException {
        String pkg = base + "." + domain.getName() + ".repo";
        File dir = new File(root, pkg.replace('.', '/'));
        var j = new StringBuilder("package ").append(pkg).append(";\n\n");
        j.append("import com.servpp.service.repository.TableQuery;\n\n");
        j.append("/** The SQL of every repository query of domain ").append(domain.getName()).append(" (generated). */\n");
        j.append("public final class ").append(RepoEmit.queriesClassName(domain.getName())).append(" {\n");
        j.append("    private ").append(RepoEmit.queriesClassName(domain.getName())).append("() { }\n\n");
        var services = domain.servicesWithRepositoryRules();
        for (int s = 0; s < services.size(); s++) {
            var service = services.get(s);
            var rules = service.getScopeItem().getRepositoryHydrationRules();
            for (int k = 0; k < rules.size(); k++) {
                var rule = rules.get(k);
                if (!rule.queryForm()) continue;
                var projection = service.getRepositoryResultProjection(rule.responseMethodName());
                var owner = projection == null ? domain.getName() : RepoEmit.repositoryResultOwner(service, projection.source());
                var catalog = catalogs.get(owner);
                if (catalog == null || projection != null && catalog.tableForBusinessType(rule.objectType()).isEmpty())
                    throw new IllegalStateException("SPP_REPOSITORY_QUERY: missing player table " + owner + "." + rule.objectType());
                j.append("    /** ").append(service.getFuncName()).append(", read ").append(k).append(" */\n");
                j.append("    public static final TableQuery ").append(RepoEmit.queryConstantName(s, k)).append(" = ")
                        .append(query(catalogs, catalog, rule, service.getScopeItem())).append(";\n");
            }
        }
        j.append("}\n");
        Files.writeString(new File(dir, RepoEmit.queriesClassName(domain.getName()) + ".java").toPath(), j.toString(), StandardCharsets.UTF_8);
    }

    private static String query(Map<String, AppDdlCatalog> catalogs, AppDdlCatalog catalog,
                                RepositoryHydrationRule rule, ScopeItem scope) {
        boolean locked = scope.isRepositoryReadLocked();
        var found = catalog.tableForBusinessType(rule.objectType());
        // A query of a type with no table in this domain fails when it runs, where the repository looks the table up.
        if (found.isEmpty()) return "null";
        var table = found.get();
        var conditions = new ArrayList<String>();
        var shape = new ArrayList<Integer>();
        var order = new LinkedHashMap<String, Boolean>();
        var tuple = new ArrayList<String>();
        RepositoryHydrationRule.Op tupleOp = null;
        boolean cacheable = !locked && "caffeine".equals(table.sharedCache());
        for (var target : rule.keyTargets()) {
            var path = scope.queryPath(target);
            if (path != null) {
                cacheable = false;
                boolean list = target.op() == RepositoryHydrationRule.Op.IN;
                conditions.add(predicate(catalogs, catalog, table, path, list ? " in (" + TableQuery_LIST_MARK + ")" : " = ?"));
                shape.add(list ? -1 : 1);
                continue;
            }
            String name = column(catalog, table, target.getRepositoryObjectIdPath());
            String column = "p." + identifier(name);
            if (target.op() == RepositoryHydrationRule.Op.IN) {
                conditions.add(column + " in (" + TableQuery_LIST_MARK + ")");
                shape.add(-1);
            } else if (target.tuple()) {
                tuple.add(name);
                tupleOp = target.op();
            } else if (target.op() == RepositoryHydrationRule.Op.EQ) {
                conditions.add(column + " = ?");
                shape.add(1);
            } else {
                conditions.add(range(List.of(column), target.op(), 0));
                shape.add(1);
                order.put(name, rule.descending());
            }
        }
        if (tupleOp != null) {
            conditions.add(range(tuple.stream().map(name -> "p." + identifier(name)).toList(), tupleOp, 0));
            shape.add(tuple.size());
            for (String name : tuple) order.put(name, rule.descending());
        }
        for (String key : table.primaryKeys()) order.putIfAbsent(key, false);
        var recheck = new ArrayList<>(conditions);
        for (String key : table.primaryKeys()) recheck.add("p." + identifier(key) + " = ?");
        int limit = rule.limit();
        String plain = select(table, catalog, conditions, order, limit, false);
        String lockedSql = locked && limit == 0 ? select(table, catalog, conditions, order, 0, true) : null;
        String recheckSql = locked ? select(table, catalog, recheck, order, 0, true) : null;
        return "new TableQuery(" + limit + ", " + locked + ", new int[]{" + shape.stream().map(String::valueOf).collect(Collectors.joining(", "))
                + "}, new String[]{" + order.keySet().stream().map(RepositoryTableGenerator::str).collect(Collectors.joining(", "))
                + "}, new boolean[]{" + order.values().stream().map(String::valueOf).collect(Collectors.joining(", ")) + "},\n            "
                + RepositoryTableGenerator.str(plain) + ",\n            " + (lockedSql == null ? "null" : RepositoryTableGenerator.str(lockedSql))
                + ",\n            " + (recheckSql == null ? "null" : RepositoryTableGenerator.str(recheckSql))
                + (cacheable ? ", true" : "") + ")";
    }

    private static String column(AppDdlCatalog catalog, AppDdlCatalog.Table table, String path) {
        String[] columns = table.columns().stream().map(AppDdlCatalog.Column::name).toArray(String[]::new);
        String[] normalized = java.util.Arrays.stream(columns).map(RepositoryTableGenerator::norm).toArray(String[]::new);
        var owners = catalog.roleStorage().values().stream().filter(AppDdlCatalog.RoleStorage::independent)
                .map(role -> new TableOps.Owner(role.type(), role.primaryKey())).toArray(TableOps.Owner[]::new);
        return TableOps.columnFor(path, table.businessType(), owners, columns, normalized)
                .orElseThrow(() -> new IllegalStateException(
                        "SPP_REPOSITORY_QUERY: no column for " + path + " in table " + table.name()));
    }

    // Keep the outer SELECT (including its revision, ordering and lock) identical to a direct read.
    private static String predicate(Map<String, AppDdlCatalog> catalogs, AppDdlCatalog catalog,
                                    AppDdlCatalog.Table table, RepositoryQueryPath path, String comparison) {
        var sql = new StringBuilder();
        String source = "p";
        int depth = 0;
        for (var step : path.steps()) {
            var nextCatalog = catalogs.get(step.domain());
            var next = nextCatalog.table(step.table().getName()).orElseThrow();
            String alias = "q" + ++depth;
            sql.append("exists (select 1 from ").append(identifier(next.name())).append(" ").append(alias).append(" where ");
            if (step.slot() != null) {
                var role = catalog.roleStorage().get(table.businessType());
                String link = role.performerTable().isBlank() ? source + "." + identifier("spp_performer_" + step.slot())
                        : "(select l." + PERFORMER_KEY + " from " + identifier(role.performerTable()) + " l where l." + ROLE_ID + "="
                        + source + "." + identifier(role.primaryKey()) + " and l." + ROLE_TYPE + "='" + role.type()
                        + "' and l." + PERFORMER_TYPE + "='" + step.slot() + "')";
                // An independent identity has exactly one framework-generated string in its stored link.
                sql.append("cast(").append(link).append(" as varchar) = concat('{\"$identity\":\"', ")
                        .append(alias).append(".").append(identifier(next.primaryKeys().getFirst())).append(", '\"}') and ");
            } else {
                for (int i = 0; i < next.primaryKeys().size(); i++) {
                    String key = next.primaryKeys().get(i);
                    String local = step.association() == null ? step.mappedKeys().get(i) : step.association() + "." + key;
                    sql.append(source).append(".").append(identifier(column(catalog, table, local))).append(" = ")
                            .append(alias).append(".").append(identifier(key)).append(" and ");
                }
            }
            catalog = nextCatalog;
            table = next;
            source = alias;
        }
        return sql.append(source).append(".").append(identifier(column(catalog, table, path.field())))
                .append(comparison).append(")".repeat(depth)).toString();
    }

    private static final String TableQuery_LIST_MARK = com.servpp.service.repository.TableQuery.LIST_MARK;

    private static String range(List<String> columns, RepositoryHydrationRule.Op op, int index) {
        String column = columns.get(index);
        String strict = op == RepositoryHydrationRule.Op.GT || op == RepositoryHydrationRule.Op.GE ? ">" : "<";
        if (index == columns.size() - 1) {
            String inclusive = op == RepositoryHydrationRule.Op.GE || op == RepositoryHydrationRule.Op.LE ? "=" : "";
            return column + " " + strict + inclusive + " ?";
        }
        return "(" + column + " " + strict + " ? or (" + column + " = ? and " + range(columns, op, index + 1) + "))";
    }
}
