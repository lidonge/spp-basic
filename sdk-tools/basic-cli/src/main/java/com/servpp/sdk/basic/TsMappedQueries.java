package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.sdk.CompilationException;
import org.w3c.dom.Element;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

import static com.servpp.sdk.basic.SpringDomainEmitter.variable;
import static com.servpp.sdk.basic.TsNestEmitter.*;

/**
 * APP query services mapped to SQL ({@code query rows using mybatis "mappers/m.xml#stmt" svc;}): the statement is read
 * from the mapper file at generation time, its identifiers are quoted the way the generated schema names them and it
 * runs as one parameterized PostgreSQL statement.
 */
final class TsMappedQueries {
    /** The project source tree the mapper references are relative to. */
    static Path source;

    private static final Pattern PARAMETER = Pattern.compile("#\\{\\s*([A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*)\\s*}");
    private static final Pattern TOKEN = Pattern.compile(
            "'(?:[^']|'')*'|\"(?:[^\"]|\"\")*\"|\\$[0-9]+(?:::[a-z]+)?|[A-Za-z_][A-Za-z0-9_]*|[0-9][0-9.]*|\\s+|.",
            Pattern.DOTALL);
    private static final Set<String> WORDS = Set.of("select", "from", "where", "group", "by", "order", "as", "and", "or",
            "union", "all", "not", "null", "is", "in", "case", "when", "then", "else", "end", "asc", "desc", "distinct",
            "having", "join", "left", "right", "inner", "outer", "on", "between", "like", "limit", "exists", "true", "false");

    record Mapped(String name, SppService service, int argument, String member, SppLocalVar target, SppClass result,
                  boolean collection, String sql, List<String> values) { }

    private TsMappedQueries() { }

    static List<Mapped> plan(SppService service, int[] counter) throws CompilationException {
        var scope = service.getScopeItem();
        String name = service.getFuncName();
        if (service.getServiceType() != com.servpp.lang.general.IConstance.ServiceType.query || !scope.isLocal()
                || scope.isAsync() || service.hasLocalServiceBinding() || !scope.getRepositoryHydrationRules().isEmpty()
                || !service.getRoleHydrations().isEmpty())
            throw unsupported("combined or non-local APP MyBatis query binding on " + name);
        var formals = service.getServiceBody().getSppLocalVarList();
        var plans = new ArrayList<Mapped>();
        for (var binding : scope.getQueryBindings()) {
            if (!"mybatis".equals(binding.provider())) throw unsupported("custom APP query provider " + binding.provider() + " on " + name);
            var formal = formals.get(binding.argumentIndex());
            var target = binding.member().isEmpty() ? formal
                    : service.getServiceBody().getQualifieField(formal.getName() + "." + binding.member());
            if (target == null || !(target.getType() instanceof SppClass result) || result.getType() == null
                    || target.getArrayDimension() != 0 && !target.isParticipantCollection())
                throw unsupported("non-participant APP MyBatis query result on " + name);
            if (!binding.member().isEmpty()) throw unsupported("nested APP MyBatis query result on " + name);
            String text = statement(binding.reference(), result.getName());
            var values = new ArrayList<String>();
            var matcher = PARAMETER.matcher(text);
            var sql = new StringBuilder();
            int last = 0;
            while (matcher.find()) {
                sql.append(text, last, matcher.start());
                String path = matcher.group(1);
                String[] parts = path.split("\\.", 2);
                var owner = formals.stream().filter(candidate -> parts[0].equals(candidate.getParticipantWireName())).findFirst().orElse(null);
                var field = owner == null || parts.length < 2 ? null
                        : service.getServiceBody().getQualifieField(owner.getName() + "." + parts[1]);
                if (field == null) throw unsupported("parameter " + path + " of APP MyBatis query on " + name);
                values.add(valueOf(owner.getName() + "." + parts[1], field));
                sql.append('$').append(values.size()).append("::").append(cast(field));
                last = matcher.end();
            }
            sql.append(text.substring(last));
            plans.add(new Mapped(name + "Mapped" + (++counter[0]), service, binding.argumentIndex(), binding.member(),
                    target, result, target.isParticipantCollection(), quoteIdentifiers(sql.toString()), values));
        }
        return plans;
    }

    private static String cast(SppLocalVar field) throws CompilationException {
        return switch (field.getType().getName()) {
            case "Date" -> "date";
            case "long" -> "bigint";
            case "int", "short" -> "integer";
            case "String", "char" -> "text";
            case "boolean" -> "boolean";
            case "decimal", "BigDecimal" -> "numeric";
            default -> throw unsupported("parameter type " + field.getType().getName() + " of an APP MyBatis query");
        };
    }

    private static String valueOf(String path, SppLocalVar field) throws CompilationException {
        String[] parts = path.split("\\.", 2);
        String reference = variable(parts[0]) + (parts.length == 2 ? "?." + parts[1].replace(".", "?.") : "");
        return switch (field.getType().getName()) {
            case "Date" -> "writeDateColumn(" + reference + " ?? null)";
            case "long", "int", "short", "decimal", "BigDecimal" -> "(" + reference + " == null ? null : String(" + reference + "))";
            default -> "(" + reference + " ?? null)";
        };
    }

    /** The statement body of the referenced mapper file, with parameters still written as {@code #{path}}. */
    private static String statement(String reference, String resultType) throws CompilationException {
        int separator = reference.lastIndexOf('#');
        if (source == null || separator <= 0 || separator == reference.length() - 1)
            throw unsupported("APP MyBatis query reference " + reference);
        String resource = reference.substring(0, separator);
        try {
            Path file = source.resolve(resource).normalize().toRealPath();
            if (!file.startsWith(source.toRealPath()) || !resource.endsWith(".xml") || !Files.isRegularFile(file))
                throw unsupported("APP MyBatis query mapper outside the source tree " + reference);
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new org.xml.sax.InputSource(new StringReader("")));
            var mapper = builder.parse(file.toFile()).getDocumentElement();
            String id = reference.substring(separator + 1);
            Element select = null;
            var children = mapper.getChildNodes();
            for (int index = 0; index < children.getLength(); index++) {
                if (children.item(index) instanceof Element child && "select".equals(child.getTagName())
                        && id.equals(child.getAttribute("id"))) {
                    if (select != null) throw unsupported("duplicate APP MyBatis statement " + reference);
                    select = child;
                }
            }
            if (select == null || select.hasAttribute("resultMap") || select.hasAttribute("parameterMap")
                    || select.hasAttribute("databaseId") || select.hasAttribute("parameterType")
                    || !Set.of("", "result", resultType).contains(select.getAttribute("resultType"))
                    || select.getTextContent().contains("${"))
                throw unsupported("APP MyBatis query mapping " + reference);
            if (select.getElementsByTagName("*").item(0) instanceof Element tag) {
                String alternative = switch (tag.getTagName()) {
                    case "if" -> "express the condition in static SQL with bound #{...} values";
                    case "include" -> "inline the referenced SQL fragment in the <select>";
                    default -> "use a static <select> with bound #{...} values";
                };
                throw unsupported("MyBatis <" + tag.getTagName() + "> in " + reference + " (" + alternative + ")");
            }
            return select.getTextContent().trim();
        } catch (CompilationException failure) {
            throw failure;
        } catch (Exception failure) {
            throw unsupported("unreadable APP MyBatis query mapper " + reference + " (" + failure + ")");
        }
    }

    /** Bare identifiers name the upper-case quoted columns and tables of the generated schema. */
    private static String quoteIdentifiers(String sql) {
        var out = new StringBuilder();
        var matcher = TOKEN.matcher(sql);
        var tokens = new ArrayList<String>();
        while (matcher.find()) tokens.add(matcher.group());
        for (int index = 0; index < tokens.size(); index++) {
            String token = tokens.get(index);
            if (!token.matches("[A-Za-z_][A-Za-z0-9_]*") || WORDS.contains(token.toLowerCase(Locale.ROOT))) {
                out.append(WORDS.contains(token.toLowerCase(Locale.ROOT)) ? token.toLowerCase(Locale.ROOT) : token);
                continue;
            }
            int next = index + 1;
            while (next < tokens.size() && tokens.get(next).isBlank()) next++;
            boolean call = next < tokens.size() && tokens.get(next).equals("(");
            // "2::bigint" style casts are not words: only the cast names after a double colon are left alone.
            boolean cast = index >= 2 && tokens.get(index - 1).equals(":") && tokens.get(index - 2).equals(":");
            out.append(call || cast ? token : "\"" + token.toUpperCase(Locale.ROOT) + "\"");
        }
        return out.toString();
    }

    static String function(Mapped query) throws CompilationException {
        var ts = new StringBuilder();
        String root = variable(query.service().getServiceBody().getSppLocalVarList().get(query.argument()).getName());
        var signature = TsScenarios.signature(query.service());
        ts.append("export async function ").append(query.name()).append("($db: Kysely<Database>, $lock: boolean")
                .append(signature.isEmpty() ? "" : ", " + signature).append(") {\n");
        if (!query.collection())
            ts.append("  if (").append(root).append(" == null) throw new Rejection('QUERY_PARTICIPANT_INSTANCE_REQUIRED');\n");
        ts.append("  const $result = await $db.executeQuery(CompiledQuery.raw(").append(quote(query.sql()))
                .append(", [").append(String.join(", ", query.values())).append("]));\n");
        var names = new LinkedHashMap<String, String>();
        var dates = new ArrayList<String>();
        for (var field : query.result().getSppFieldList()) {
            names.put(field.getName().toLowerCase(Locale.ROOT), field.getName());
            if ("DateTime".equals(field.getType().getName()))
                throw unsupported("DateTime result field " + query.result().getName() + "." + field.getName() + " of an APP MyBatis query");
            if ("Date".equals(field.getType().getName())) dates.add(quote(field.getName()));
        }
        ts.append("  const $names: Record<string, string> = {");
        names.forEach((lower, name) -> ts.append(" ").append(quote(lower)).append(": ").append(quote(name)).append(","));
        ts.append(" };\n  const $dates = new Set<string>([").append(String.join(", ", dates)).append("]);\n");
        ts.append("  const $items = ($result.rows as Array<Record<string, unknown>>).map(($row) => {\n")
                .append("    const $value: Record<string, unknown> = {};\n")
                .append("    for (const [$key, $cell] of Object.entries($row)) {\n")
                .append("      const $name = $names[$key.toLowerCase()] ?? $key;\n")
                .append("      $value[$name] = $cell != null && $dates.has($name) ? readDateColumn(String($cell)) : $cell;\n")
                .append("    }\n    const $item = model.read").append(query.result().getName()).append("($value);\n")
                .append("    confirmIdentity($item, true);\n    return $item;\n  });\n");
        if (query.collection()) {
            ts.append("  ").append(root).append(".length = 0;\n  for (const $item of $items) ").append(root)
                    .append(".push($item);\n  return true;\n}\n\n");
        } else {
            ts.append("  if ($items.length > 1) throw new Rejection('REPOSITORY_SCALAR_QUERY_AMBIGUOUS');\n")
                    .append("  confirmIdentity(").append(root).append(", $items.length === 1);\n")
                    .append("  if ($items.length === 0) return false;\n  Object.assign(").append(root)
                    .append(", $items[0]);\n  return true;\n}\n\n");
        }
        return ts.toString();
    }
}
