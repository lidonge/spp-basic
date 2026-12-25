package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.RepositoryHydrationRule;
import com.servpp.lang.models.app.RepositoryHydrationRule.Op;
import com.servpp.sdk.CompilationException;

import java.util.*;

import static com.servpp.sdk.basic.SpringDomainEmitter.variable;
import static com.servpp.sdk.basic.TsNestEmitter.*;
import static com.servpp.sdk.basic.TsScenarios.parameters;
import static com.servpp.sdk.basic.TsRepository.*;

final class TsQueries {
    private final TsRepository repository;
    private final TsRoles roles;
    private final Map<SppService, Map<RepositoryHydrationRule, Query>> queries = new LinkedHashMap<>();
    private int nextQuery;
    private final Map<SppService, List<TsMappedQueries.Mapped>> mapped = new LinkedHashMap<>();
    private final int[] mappedCounter = {0};

    /** {@code constant} is the S++ literal of a named business constant the column is compared with (no argument is read), else null. */
    private record Argument(SpringDomainEmitter.Column column, SppLocalVar formal, String property, Op op, boolean tuple,
                            String constant, List<Hop> hops) {
        Argument(SpringDomainEmitter.Column column, SppLocalVar formal, String property, Op op, boolean tuple, String constant) {
            this(column, formal, property, op, tuple, constant, List.of());
        }
    }
    /** One correlated step of a joined predicate: the table reached and its key columns paired with the columns that name them. */
    private record Hop(SpringDomainEmitter.Table table, List<SpringDomainEmitter.Column> locals) { }
    private record Query(SppService service, String name, SpringDomainEmitter.Table table, List<Argument> inputs,
                         SppLocalVar formal, String member, SppClass result, boolean collection,
                         Map<String, String> fields, RepositoryHydrationRule rule, boolean hydrate,
                         boolean identityBatch) { }

    TsQueries(TsRepository repository, TsRoles roles) {
        this.repository = repository;
        this.roles = roles;
    }

    boolean handles(SppService service) {
        var scope = service.getScopeItem();
        return service.getServiceType() == com.servpp.lang.general.IConstance.ServiceType.query
                && !service.hasBusinessImplementation() && !service.isImplicitParticipantCrud()
                && scope != null && (!scope.getRepositoryHydrationRules().isEmpty() || scope.hasQueryBindings());
    }

    private Query plan(SppService service, RepositoryHydrationRule rule) throws CompilationException {
        var table = repository.table(rule.objectType());
        String context = "APP repository query " + service.getFuncName();
        if (table == null || !rule.keyRewrites().isEmpty())
            throw unsupported(context);
        var formals = parameters(service);
        String[] path = rule.responseMethodName().split("\\.", 2);
        var formal = formals.stream().filter(value -> value.getName().equals(path[0])).findFirst().orElse(null);
        var field = service.getServiceBody().getQualifieField(rule.responseMethodName());
        String member = path.length == 2 ? path[1] : "";
        if (formal == null || field == null || !(field.getType() instanceof SppClass result)
                || result.getType() == null || field.getArrayDimension() != 0 && !field.isParticipantCollection()
                || !member.isEmpty() && formal.getArrayDimension() != 0)
            throw unsupported("result of " + context);
        boolean collection = field.isParticipantCollection();
        var projection = service.getRepositoryResultProjection(rule.responseMethodName());
        var fields = new LinkedHashMap<String, String>();
        if (result == table.model()) {
            if (table.relationships() != null)
                throw unsupported("linked role result of " + context);
            table.columns().forEach(column -> fields.put(column.property(), column.property()));
        } else {
            if (projection == null || projection.projection() != null) throw unsupported("projection of " + context);
            for (var fact : projection.fields().entrySet()) {
                var column = table.column(fact.getValue());
                var target = result.getField(fact.getKey());
                if (column == null || target == null || !type(column.field(), "").equals(type(target, "")))
                    throw unsupported("projected field " + fact.getKey() + " of " + context);
                fields.put(fact.getKey(), fact.getValue());
            }
        }
        boolean hydrate = false;
        for (var hydration : service.getRoleHydrations()) {
            if (hydration.participantIndex() != formals.indexOf(formal) || !member.isEmpty())
                throw unsupported("performer hydration of a non-result participant in " + context);
            // A same-table projection that contains every stored fact already supplies the performer.
            boolean complete = hydration.performer() == table.model() && projection != null
                    && hydration.binding().getTarget().equals(repository.domainName() + ".find" + table.model().getName())
                    && fields.values().containsAll(table.columns().stream().map(SpringDomainEmitter.Column::property).toList());
            hydrate |= !complete;
        }
        // A collection filled in place, every element read by its own key (an identity batch, not one filter).
        int formalIndex = formals.indexOf(formal);
        boolean batch = collection && !rule.queryForm() && member.isEmpty() && !rule.keyTargets().isEmpty()
                && rule.keyTargets().stream().allMatch(key -> !key.isConstant() && key.argumentIndex() == formalIndex);
        if (batch && (hydrate || result != table.model() || rule.keyTargets().stream().anyMatch(key -> service.getScopeItem().queryPath(key) != null)))
            throw unsupported("projected or hydrated identity batch of " + context);
        var arguments = new ArrayList<Argument>();
        for (var key : rule.keyTargets()) {
            var plain = table.column(key.getRepositoryObjectIdPath());
            var hops = new ArrayList<Hop>();
            var joined = service.getScopeItem().queryPath(key);
            if (joined != null) {
                var from = table;
                for (var step : joined.steps()) {
                    var target = repository.table(step.table().getEntity().getName());
                    if (target == null || !repository.domainName().equals(step.domain()) || step.slot() != null)
                        throw unsupported("external or independent performer query path to " + step.table().getName()
                                + " of " + context);
                    var locals = new ArrayList<SpringDomainEmitter.Column>();
                    for (int index = 0; index < target.keys().size(); index++) {
                        String local = step.association() == null ? step.mappedKeys().get(index)
                                : step.association() + "." + target.keys().get(index).property();
                        var named = from.column(local);
                        if (named == null) throw unsupported("unmapped join key " + local + " on " + from.name() + " of " + context);
                        locals.add(named);
                    }
                    hops.add(new Hop(target, locals));
                    from = target;
                }
                plain = from.column(joined.field());
            }
            final var column = plain;
            if (key.isConstant() && joined != null) throw unsupported("constant joined predicate of " + context);
            if (key.isConstant()) {
                var named = service.getDeclaringDomain().getConstants().values().stream()
                        .filter(constant -> constant.getJavaValue().equals(key.constant())
                                && constant.getType().getName().equals(column == null ? null : column.field().getType().getName()))
                        .findFirst().orElse(null);
                if (column == null || column.field().isQuantum() || named == null || key.op() == Op.IN)
                    throw unsupported("constant predicate " + key.getObjectIdPath() + " of " + context);
                arguments.add(new Argument(column, null, key.getObjectIdPath(), key.op(), key.tuple(), named.getLiteral()));
                continue;
            }
            var input = formals.get(key.argumentIndex());
            String property = key.getObjectIdPath();
            var value = property.equals("@value") ? input
                    : service.getServiceBody().getQualifieField(input.getName() + "." + property);
            if (column == null || column.field().isQuantum() || value == null
                    || value.getArrayDimension() != (key.op() == Op.IN ? 1 : 0)
                    || !value.getType().getName().equals(column.field().getType().getName())
                    || input.getArrayDimension() != 0 && !property.equals("@value") && !batch
                    || joined != null && (key.tuple() || key.op() != Op.EQ && key.op() != Op.IN))
                throw unsupported("predicate " + property + " of " + context);
            arguments.add(new Argument(column, input, property, key.op(), key.tuple(), null, List.copyOf(hops)));
        }
        if (collection && service.getScopeItem().isOptionalRepository() && !batch)
            throw unsupported("optional collection result of " + context);
        return new Query(service, service.getFuncName() + "Query" + (++nextQuery), table, arguments,
                formal, member, result, collection, fields, rule, hydrate, batch);
    }

    void emitCall(StringBuilder ts, String indent, SppServiceCall call, boolean transactional,
                  Set<String> identities, String db) throws CompilationException {
        var service = call.getCallee();
        if (!call.getSharedPlayerBindings().isEmpty())
            throw unsupported("adapted arguments of APP repository query " + service.getFuncName());
        if (call.getBoundReadKeys().stream().anyMatch(SppServiceCall.BoundReadKey::blank))
            throw unsupported("explicit BLANK key for APP repository query " + service.getFuncName());
        var scope = service.getScopeItem();
        if (scope.isRepositoryReadLocked() && !transactional)
            throw unsupported("locked APP query without a LOCAL transaction on " + service.getFuncName());
        var args = new ArrayList<String>();
        args.add(transactional ? "trx" : db);
        args.add(Boolean.toString(transactional));
        for (var actual : call.getSppParameterList()) {
            String path = TsScenarios.readPath(actual.getName());
            args.add(actual.getName().contains(".") && actual.getType() instanceof SppClass model
                    && model.getType() != null ? path + "!" : path);
        }
        if (scope.hasQueryBindings()) {
            var bound = mapped.get(service);
            if (bound == null) mapped.put(service, bound = TsMappedQueries.plan(service, mappedCounter));
            for (var query : bound) {
                String target = call.getSppParameterList().get(query.argument()).getName();
                ts.append(indent);
                if (identities.contains(target)) ts.append(TsScenarios.identityFlag(target)).append(" = ");
                ts.append("await queries.").append(query.name()).append("(").append(String.join(", ", args)).append(");\n");
            }
            return;
        }
        var plans = queries.computeIfAbsent(service, ignored -> new LinkedHashMap<>());
        for (var rule : scope.getRepositoryHydrationRules()) {
            var query = plans.get(rule);
            if (query == null) {
                query = plan(service, rule);
                plans.put(rule, query);
            }
            String target = call.getSppParameterList().get(parameters(service).indexOf(query.formal())).getName();
            if (!query.member().isEmpty()) target += "." + query.member();
            ts.append(indent);
            if (identities.contains(target)) ts.append(TsScenarios.identityFlag(target)).append(" = ");
            ts.append("await queries.").append(query.name()).append("(").append(String.join(", ", args)).append(");\n");
        }
    }

    List<String> providerQueries(SppService service) throws CompilationException {
        var plans = queries.computeIfAbsent(service, ignored -> new LinkedHashMap<>());
        for (var rule : service.getScopeItem().getRepositoryHydrationRules()) {
            if (!plans.containsKey(rule)) plans.put(rule, plan(service, rule));
        }
        return plans.values().stream().map(Query::name).toList();
    }

    String emit() throws CompilationException {
        var ts = new StringBuilder("""
                import { sql, type Kysely } from 'kysely';
                import { decimal, type Decimal } from './decimal';
                import { writeDateColumn } from './dates';
                import * as model from './model';
                import { Rejection } from './problem';
                import { canonicalBlank, decodeStoredText, encodeStoredText } from './text';
                import { confirmIdentity, isIdentified, readStoredJson, rememberStorageRevision, writeStoredJson } from './wire';
                import * as repository from './repository';
                import type { Database } from './repository';

                """);
        ts.insert(0, TsRepository.instantImport(repository.domain(), "./"));
        for (var plans : queries.values()) for (var query : plans.values()) emitQuery(ts, query);
        for (var bound : mapped.values()) for (var query : bound) ts.append(TsMappedQueries.function(query));
        if (!mapped.isEmpty()) ts.insert(0, "import { CompiledQuery } from 'kysely';\nimport { readDateColumn } from './dates';\n");
        if (queries.values().stream().flatMap(plans -> plans.values().stream()).anyMatch(Query::hydrate))
            ts.insert(0, "import * as roles from './roles';\n");
        if (queries.values().stream().flatMap(plans -> plans.values().stream())
                .anyMatch(query -> !TsMembers.of(query.result()).isEmpty() || !otherOwners(query).isEmpty()))
            ts.insert(0, "import * as members from './member-views';\n");
        return ts.toString();
    }

    /** The single-valued participants of the read service, other than the one it reads, that own stored member collections. */
    private static List<SppLocalVar> otherOwners(Query query) {
        return parameters(query.service()).stream()
                .filter(value -> value.getArrayDimension() == 0 && value.getType() instanceof SppClass type
                        && !TsMembers.of(type).isEmpty()
                        && !(value == query.formal() && query.member().isEmpty()))
                .toList();
    }

    private void emitQuery(StringBuilder ts, Query query) throws CompilationException {
        var table = query.table();
        var rule = query.rule();
        var formal = query.formal();
        String root = variable(formal.getName());
        String target = query.member().isEmpty() ? root : root + "." + query.member();
        var signature = TsScenarios.signature(query.service());
        ts.append("export async function ").append(query.name()).append("($db: Kysely<Database>, $lock: boolean")
                .append(signature.isEmpty() ? "" : ", " + signature).append(") {\n");
        int lastDot = target.lastIndexOf('.');
        if (lastDot >= 0) {
            String owner = target.substring(0, lastDot).replace(".", "?.");
            ts.append("  if (").append(owner)
                    .append(" == null) throw new Rejection('QUERY_PARTICIPANT_OWNER_REQUIRED');\n");
        }
        if (!query.collection())
            ts.append("  if (").append(target)
                    .append(" == null) throw new Rejection('QUERY_PARTICIPANT_INSTANCE_REQUIRED');\n");
        // A read service stores the member views of every single-valued participant that has a key, not only of the one it
        // reads (native memberReads walks all of them), so a later += or -= on such a participant is accepted.
        for (var other : otherOwners(query))
            TsMembers.emitKeyedLoads(ts, "  ", "members", TsMembers.of((SppClass) other.getType()), "$db", variable(other.getName()));
        if (query.identityBatch()) {
            emitBatch(ts, query, target);
            return;
        }
        var predicates = new ArrayList<String>();
        var order = new LinkedHashMap<String, String>();
        var tupleColumns = new ArrayList<String>();
        var tupleValues = new ArrayList<String>();
        var tupleKeys = new ArrayList<String>();
        Op tupleOp = null;
        for (var input : query.inputs()) {
            String value = input.constant() != null ? TsExpressions.literal(input.constant())
                    : variable(input.formal().getName());
            if (input.constant() == null && !input.property().equals("@value")) value += "?." + input.property().replace(".", "?.");
            String key = "$key" + (predicates.size() + tupleValues.size());
            String column = input.column().name();
            boolean requireNonblank = isString(input) && repository.blankKey(table, input.column()) == null;
            if (input.op() == Op.IN) {
                ts.append("  const ").append(key).append(" = (").append(value).append(" ?? [])");
                if (repository.blankKey(table, input.column()) != null)
                    ts.append(".map((item) => ").append(repository.keyValue(table, input.column(), "item")).append(")");
                ts.append(".filter((item) => item != null");
                if (requireNonblank) ts.append(" && item.trim() !== ''");
                ts.append(").map((item) => ").append(encodeValue(table, input.column(), "item", false)).append(");\n");
                predicates.add(".where((eb) => " + key + ".length === 0 ? sql<boolean>`false` : "
                        + (input.hops().isEmpty() ? "eb(" + column + ", 'in', " + key + ")"
                        : joined(table, input, "'in'", key)) + ")");
                continue;
            }
            String raw = "$value" + (predicates.size() + tupleValues.size());
            ts.append("  const ").append(raw).append(" = ")
                    .append(repository.keyValue(table, input.column(), input.constant() != null ? value : value + " ?? null")).append(";\n");
            String missing = raw + " == null" + (requireNonblank ? " || " + raw + ".trim() === ''" : "");
            if (!rule.queryForm() && !rule.appDdlInferred() && input.constant() == null)
                ts.append("  if (").append(missing).append(") throw new Rejection(")
                        .append(quote(input.property() + " is required for repository query")).append(");\n");
            ts.append("  const ").append(key).append(" = ").append(input.constant() != null ? "" : missing + " ? null : ")
                    .append(encodeValue(table, input.column(), raw, false)).append(";\n");
            if (input.op() != Op.EQ) order.put(input.column().name(), rule.descending() ? "desc" : "asc");
            if (input.tuple()) {
                tupleColumns.add("${eb.ref(" + column + ")}");
                tupleValues.add("${" + key + "}");
                tupleKeys.add(key + " === null");
                if (tupleOp != null && tupleOp != input.op()) throw unsupported("mixed tuple operators in " + query.name());
                tupleOp = input.op();
            } else {
                predicates.add(input.constant() != null
                        ? ".where((eb) => eb(" + column + ", '" + operator(input.op()) + "', " + key + "))"
                        : ".where((eb) => " + key + " === null ? sql<boolean>`false` : "
                        + (input.hops().isEmpty() ? "eb(" + column + ", '" + operator(input.op()) + "', " + key + ")"
                        : joined(table, input, "'" + operator(input.op()) + "'", key)) + ")");
            }
        }
        if (tupleOp != null) predicates.add(".where((eb) => " + String.join(" || ", tupleKeys)
                + " ? sql<boolean>`false` : sql<boolean>`(" + String.join(", ", tupleColumns)
                + ") " + operator(tupleOp) + " (" + String.join(", ", tupleValues) + ")`)");
        table.keys().forEach(key -> order.putIfAbsent(key.name(), "asc"));
        boolean storedModel = query.result() == table.model();
        ts.append("  const $select = $db.selectFrom(").append(table.name()).append(").selectAll()")
                .append(TsRepository.selectInstants(table)).append("\n");
        if (storedModel && !table.hasQuantum()) ts.append("    ").append(repository.selectRevision(table)).append("\n");
        for (var predicate : predicates) ts.append("    ").append(predicate).append("\n");
        order.forEach((column, direction) -> ts.append("    .orderBy(").append(column).append(", '").append(direction).append("')\n"));
        int limit = rule.limit();
        if (!query.collection()) limit = limit > 0 ? Math.min(2, limit) : 2;
        if (limit > 0) ts.append("    .limit(").append(limit).append(")\n");
        ts.append("  ;\n  const $rows = await ($lock ? $select.forUpdate() : $select).execute();\n");
        if (query.collection()) {
            ts.append("  const $results = $rows.map(($row) => {\n    const $result = model.read")
                    .append(query.result().getName()).append("({});\n");
        } else {
            ts.append("  if ($rows.length > 1) throw new Rejection('REPOSITORY_SCALAR_QUERY_AMBIGUOUS');\n")
                    .append("  const [$row] = $rows;\n  confirmIdentity(").append(target)
                    .append(", $row !== undefined);\n");
            if (storedModel && !table.hasQuantum())
                ts.append("  if (!$row) rememberStorageRevision(").append(target).append(", null);\n");
            var layouts = TsMembers.of(query.result());
            if (layouts.isEmpty() || !query.member().isEmpty()) ts.append("  if (!$row) return false;\n");
            else {
                // a read that finds no row still gives the participant its (empty) stored views, as native does
                ts.append("  if (!$row) {\n");
                TsMembers.emitKeyedLoads(ts, "    ", "members", layouts, "$db", target);
                ts.append("    return false;\n  }\n");
            }
        }
        String result = query.collection() ? "$result" : target;
        String hydrateIndent = query.collection() ? "    " : "  ";
        if (storedModel) {
            ts.append(hydrateIndent).append("repository.hydrate").append(query.result().getName())
                    .append("(").append(result).append(", $row);\n");
        } else {
            ts.append(hydrateIndent).append("Object.assign(").append(result).append(", {\n");
            query.fields().forEach((field, property) -> ts.append(hydrateIndent).append("  ").append(quote(field)).append(": ")
                    .append(decodeColumn(table, table.column(property), "$row")).append(",\n"));
            ts.append(hydrateIndent).append("});\n");
        }
        if (query.collection()) {
            ts.append("    return $result;\n  });\n  for (const $result of $results) {\n    confirmIdentity($result, true);\n");
            TsMembers.emitLoads(ts, "    ", "members", TsMembers.of(query.result()), "$db", "$result");
            if (query.hydrate())
                ts.append("    ").append(roles.hydrate(query.service(), parameters(query.service()).indexOf(formal),
                        "$result", "$db", "$lock")).append(";\n");
            ts.append("  }\n");
            if (query.member().isEmpty())
                ts.append("  ").append(target).append(".length = 0;\n")
                        .append("  for (const $row of $results) ").append(target).append(".push($row);\n");
            else ts.append("  ").append(target).append(" = $results;\n");
        } else {
            TsMembers.emitLoads(ts, "  ", "members", TsMembers.of(query.result()), "$db", result);
            if (query.hydrate()) {
                if (!query.member().isEmpty()) throw unsupported("APP role hydration into a nested query result");
                ts.append("  return ").append(roles.hydrate(query.service(), parameters(query.service()).indexOf(formal),
                        target, "$db", "$lock")).append(";\n}\n\n");
                return;
            }
        }
        ts.append("  return true;\n}\n\n");
    }

    private void emitBatch(StringBuilder ts, Query query, String target) throws CompilationException {
        var table = query.table();
        var rule = query.rule();
        ts.append("  if (").append(target).append(" == null) throw new Rejection('QUERY_PARTICIPANT_INSTANCE_REQUIRED');\n");
        var keys = new ArrayList<String>();
        for (var input : query.inputs()) {
            String value = "$item." + input.property().replace(".", "?.");
            String nullable = "(" + value + " ?? null)";
            String key = repository.keyValue(table, input.column(), nullable);
            // Without a blank policy the key is the value itself; "x ?? null ?? ''" is rejected by tsc (TS2871).
            keys.add("String(" + (key.equals(nullable) ? value : key) + " ?? '')"
                    + (query.inputs().size() == 1 ? "" : ".replaceAll('%', '%25').replaceAll('|', '%7C')"));
        }
        String order = keys.size() == 1 ? keys.getFirst() : "[" + String.join(", ", keys) + "].join('|')";
        // Elements are read in ascending key order, so FOR UPDATE takes the row locks in that order.
        ts.append("  const $ordered = ").append(target).append(".filter(($item) => $item != null).map(($item) => ({ $item, $order: ")
                .append(order).append(" }))\n")
                .append("    .sort((a, b) => a.$order < b.$order ? -1 : a.$order > b.$order ? 1 : 0);\n")
                .append("  for (const { $item } of $ordered) {\n");
        var predicates = new ArrayList<String>();
        for (int index = 0; index < query.inputs().size(); index++) {
            var input = query.inputs().get(index);
            String value = "$item." + input.property().replace(".", "?.");
            boolean requireNonblank = isString(input) && repository.blankKey(table, input.column()) == null;
            String raw = "$value" + index;
            String key = "$key" + index;
            ts.append("    const ").append(raw).append(" = ")
                    .append(repository.keyValue(table, input.column(), value + " ?? null")).append(";\n");
            String missing = raw + " == null" + (requireNonblank ? " || " + raw + ".trim() === ''" : "");
            if (!rule.appDdlInferred())
                ts.append("    if (").append(missing).append(") throw new Rejection(")
                        .append(quote(input.property() + " is required for repository query")).append(");\n");
            ts.append("    const ").append(key).append(" = ").append(missing).append(" ? null : ")
                    .append(encodeValue(table, input.column(), raw, false)).append(";\n");
            predicates.add(".where((eb) => " + key + " === null ? sql<boolean>`false` : eb(" + input.column().name()
                    + ", '=', " + key + "))");
        }
        ts.append("    const $select = $db.selectFrom(").append(table.name()).append(").selectAll()")
                .append(TsRepository.selectInstants(table)).append("\n");
        if (!table.hasQuantum()) ts.append("      ").append(repository.selectRevision(table)).append("\n");
        for (var predicate : predicates) ts.append("      ").append(predicate).append("\n");
        ts.append("      .limit(2);\n")
                .append("    const $rows = await ($lock ? $select.forUpdate() : $select).execute();\n")
                .append("    if ($rows.length > 1) throw new Rejection('REPOSITORY_SCALAR_QUERY_AMBIGUOUS');\n")
                .append("    const [$row] = $rows;\n")
                .append("    confirmIdentity($item, $row !== undefined);\n")
                .append("    if ($row) repository.hydrate").append(query.result().getName()).append("($item, $row);\n");
        if (!table.hasQuantum()) ts.append("    else rememberStorageRevision($item, null);\n");
        TsMembers.emitLoads(ts, "    ", "members", TsMembers.of(query.result()), "$db", "$item");
        ts.append("  }\n")
                .append("  return ").append(target).append(".length > 0 && ").append(target)
                .append(".every(($item) => isIdentified($item));\n}\n\n");
    }

    /** A correlated EXISTS per step, each aliased, the last one carrying the compared column. */
    private static String joined(SpringDomainEmitter.Table root, Argument input, String operator, String key) {
        var expression = new StringBuilder();
        String outer = unquote(root.name());
        var from = root;
        int depth = input.hops().size();
        for (int index = 0; index < depth; index++) {
            var hop = input.hops().get(index);
            String alias = "q" + (index + 1);
            expression.append(index == 0 ? "eb" : "eb" + index).append(".exists(")
                    .append(index == 0 ? "eb" : "eb" + index).append(".selectFrom(\"")
                    .append(unquote(hop.table().name())).append(" as ").append(alias)
                    .append("\").select(sql<number>`1`.as('one'))");
            for (int link = 0; link < hop.locals().size(); link++)
                expression.append(".whereRef(\"").append(alias).append('.').append(unquote(hop.table().keys().get(link).name()))
                        .append("\", '=', \"").append(outer).append('.').append(unquote(hop.locals().get(link).name())).append("\")");
            outer = alias;
            if (index + 1 < depth) expression.append(".where((eb").append(index + 1).append(") => ");
        }
        expression.append(".where(\"").append(outer).append('.').append(unquote(input.column().name())).append("\", ")
                .append(operator).append(", ").append(key).append(")");
        for (int index = depth - 1; index >= 0; index--) {
            if (index > 0) expression.append(")");
            expression.append(")");
        }
        return expression.toString();
    }

    private static String unquote(String name) {
        return name.startsWith("\"") && name.endsWith("\"") ? name.substring(1, name.length() - 1) : name;
    }

    private static boolean isString(Argument input) {
        return "String".equals(input.column().field().getType().getName());
    }

    private static String operator(Op op) {
        return switch (op) {
            case EQ -> "=";
            case GT -> ">";
            case GE -> ">=";
            case LT -> "<";
            case LE -> "<=";
            case IN -> throw new IllegalArgumentException("Membership uses a value list");
        };
    }
}
