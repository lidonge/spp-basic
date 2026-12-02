package com.servpp.sdk.basic;

import com.servpp.lang.AppCompiler;
import com.servpp.lang.ParticipantNames;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.antlr.AppLexer;
import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.lint.RepairDiagnostic;
import com.servpp.lang.models.SppProject;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ParseTree;

final class AppSyntaxMigration {
    private record SppSource(Path file, String domain, SppParser.ProgramContext program) { }
    private record AppSource(Path file, String domain, AppParser.ProgramContext program) { }
    private record Signature(SppSource source, SppParser.ServiceDefinitionContext definition,
                             List<Parameter> parameters) { }
    private record Parameter(String type, int dimension, String name, Set<String> aliases) { }
    private record Key(int index, String type, String path) { }
    private record Table(AppSource source, String type, List<String> primary, Map<String, List<String>> indexes) { }
    private record Edit(int start, int end, String replacement) { }
    record Failure(String file, int line, int column, String service, String code, String message) { }

    private final Path root;
    private final List<SppSource> spp = new ArrayList<>();
    private final List<AppSource> app = new ArrayList<>();
    private final List<Failure> failures = new ArrayList<>();
    private final Map<Path, List<Edit>> edits = new LinkedHashMap<>();
    private final Map<String, List<Signature>> signatures = new HashMap<>();
    private final Map<String, List<Table>> tables = new HashMap<>();
    private final Map<String, Integer> converted = new LinkedHashMap<>();
    private final Map<SppParser.ServiceDefinitionContext, String> providers = new HashMap<>();
    private int declarations;

    private AppSyntaxMigration(Path root) { this.root = root; }

    static Map<String, Object> run(Path root, boolean dryRun) throws IOException {
        var migration = new AppSyntaxMigration(root.toRealPath());
        return migration.migrate(dryRun);
    }

    private Map<String, Object> migrate(boolean dryRun) throws IOException {
        readSources();
        indexSources();
        for (var source : app) {
            for (var item : descendants(source.program(), AppParser.ScopeItemContext.class)) migrateItem(source, item);
        }
        if (!dryRun) applyEdits();
        return Map.of("dryRun", dryRun, "appFiles", app.size(), "sppFiles", spp.size(),
                "declarations", declarations, "converted", converted,
                "signaturesExtended", providers.size(), "filesChanged", edits.size(), "failures", failures);
    }

    private void readSources() throws IOException {
        var paths = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (!directory.equals(root) && (directory.getFileName().toString().startsWith(".")
                        || Set.of("target", "node_modules", "build").contains(directory.getFileName().toString())
                        || Files.exists(directory.resolve(".git"))))
                    return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile()) {
                    String name = file.getFileName().toString();
                    if (name.endsWith(".app") || name.endsWith(".spp")) paths.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });

        var project = new SppProject();
        for (var file : paths.stream().sorted().toList()) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            try (var observation = CompilerDiagnostics.observe(diagnostics::add)) {
                if (file.getFileName().toString().endsWith(".spp")) {
                    var tree = new SppCompiler(file.toFile(), project).parse();
                    spp.add(new SppSource(file, ParticipantNames.domain(tree), tree));
                } else {
                    var tree = new AppCompiler(file.toFile(), project).parse();
                    app.add(new AppSource(file, tree.serviceDomain().domainName().getText(), tree));
                }
            } catch (IOException invalid) {
                var diagnostic = diagnostics.stream().filter(item -> item.severity().equals("error")).findFirst();
                failures.add(new Failure(root.relativize(file).toString(),
                        diagnostic.map(RepairDiagnostic::line).orElse(0),
                        diagnostic.map(RepairDiagnostic::column).orElse(0),
                        null, "SOURCE_PARSE", "Compiler could not parse this source file."));
            }
        }
    }

    private void indexSources() {
        for (var source : spp) {
            var names = participantNames(source);
            for (var unit : source.program().compilationUnits().compilationUnit()) {
                var definition = ParticipantNames.definition(unit);
                if (definition == null) continue;
                var params = ParticipantNames.parameters(definition).stream()
                        .map(param -> parameter(names, source.domain(), param)).toList();
                var signature = new Signature(source, definition, params);
                String name = definition.Identifier().getText();
                signatures.computeIfAbsent(source.domain() + "/" + name, ignored -> new ArrayList<>()).add(signature);
            }
        }
        for (var source : app) {
            for (var table : descendants(source.program(), AppParser.TableDefineContext.class)) {
                if (table.identifyList().identifyItem().size() != 1) continue;
                String type = table.identifyList().identifyItem(0).getText();
                var primary = new ArrayList<String>();
                Map<String, List<String>> indexes = new LinkedHashMap<>();
                for (var key : table.keyDefine()) {
                    if (key.primaryKeyDefine() != null) {
                        primary.addAll(relativePaths(type, key.primaryKeyDefine().qualifiedItemList()));
                    } else if (key.indexDefine() != null) {
                        var index = key.indexDefine();
                        String name = index.Identifier() == null ? "#" + indexes.size() : index.Identifier().getText();
                        indexes.put(name, relativePaths(type, index.qualifiedItemList()));
                    }
                }
                for (var column : table.columnDefine()) {
                    if (column.columnModifier().stream().anyMatch(AppParser.ColumnPrimaryKeyContext.class::isInstance))
                        primary.add(column.columnName().getText());
                }
                tables.computeIfAbsent(source.domain() + "/" + type, ignored -> new ArrayList<>())
                        .add(new Table(source, type, primary, indexes));
            }
        }
    }

    private ParticipantNames participantNames(SppSource source) {
        var names = new ParticipantNames();
        // The closest files win if separate source sets in the directory reuse a domain name.
        spp.stream().filter(candidate -> candidate.domain().equals(source.domain()))
                .sorted(Comparator.comparingInt(candidate -> proximity(source.file(), candidate.file())))
                .forEach(candidate -> names.add(candidate.program()));
        return names;
    }

    private static Parameter parameter(ParticipantNames names, String domain,
                                       SppParser.ParameterDeclarationContext declaration) {
        var shape = ParticipantNames.shape(declaration);
        String name = declaration.Identifier() == null ? names.name(domain, shape) : declaration.Identifier().getText();
        Set<String> aliases = new HashSet<>();
        aliases.add(name);
        if (declaration.Identifier() == null) {
            aliases.add(shape.legacy());
            aliases.add(NameUtil.firstToLowerCase(shape.legacy(), true));
        }
        return new Parameter(shape.type(), shape.dimensions(), name, aliases);
    }

    private static List<String> relativePaths(String type, AppParser.QualifiedItemListContext paths) {
        return paths.qualifiedItem().stream().map(ParserRuleContext::getText)
                .map(path -> path.startsWith(type + ".") ? path.substring(type.length() + 1) : path).toList();
    }

    private void migrateItem(AppSource source, AppParser.ScopeItemContext item) {
        String service = item.scopeItemIdentifier().getText();
        var signature = findSignature(source, service);
        for (var modifier : item.scopeModifier()) {
            Token token = modifier.getStart();
            boolean repository = modifier instanceof AppParser.RepositoryModifierContext
                    || modifier instanceof AppParser.RepositoryByTypeModifierContext
                    || modifier instanceof AppParser.RepositoryByIndexModifierContext
                    || modifier instanceof AppParser.RepositoryByForeignTypeModifierContext;
            if (repository) {
                convert(source, service, token, "repository", () -> rewriteRepository(source, signature, modifier));
            } else if (modifier instanceof AppParser.PersistenceModifierContext write) {
                convert(source, service, token, "persist", () -> rewritePersist(source, signature, write));
            } else if (modifier instanceof AppParser.BusinessNumberModifierContext number
                    && number.keyTarget() instanceof AppParser.LegacyKeyTargetContext legacy) {
                convert(source, service, token, "number", () -> replace(source.file(), legacy, namedKey(signature, legacy.repositoryTarget())));
            } else if (modifier instanceof AppParser.PersistenceVersionModifierContext version
                    && version.keyTarget().stream().anyMatch(AppParser.LegacyKeyTargetContext.class::isInstance)) {
                convert(source, service, token, "compareVersion", () -> {
                    var replacements = new LinkedHashMap<AppParser.LegacyKeyTargetContext, String>();
                    for (var key : version.keyTarget()) if (key instanceof AppParser.LegacyKeyTargetContext legacy)
                        replacements.put(legacy, namedKey(signature, legacy.repositoryTarget()));
                    replacements.forEach((key, value) -> replace(source.file(), key, value));
                });
            }
        }
        for (var target : descendants(item, AppParser.ArgumentSnapshotTargetContext.class)) {
            convert(source, service, target.getStart(), "snapshot", () -> {
                var key = parseKey(target.IntegerLiteral().getText(), target.qualifiedName().getText());
                replace(source.file(), target, namedKey(signature, key));
            });
        }
    }

    private void rewritePersist(AppSource source, Signature signature, AppParser.PersistenceModifierContext write)
            throws CannotConvert {
        var targets = new ArrayList<Key>();
        for (var target : write.repositoryTarget()) targets.add(lookupKey(target));
        var first = targets.getFirst();
        var param = indexedParameter(signature, first.index());
        if (targets.stream().anyMatch(key -> key.index() != first.index() || !key.type().equals(first.type())
                || key.path().contains(".")) || !param.type().equals(first.type()) && !projectsToStored(signature, param, first.type())) {
            throw unsupported("PERSIST_COMPLEX_KEYS", "Write keys need one participant and scalar columns on its type.");
        }
        String keys = String.join(", ", targets.stream().map(Key::path).toList());
        replace(source.file(), write, "persist " + param.name() + " " + write.persistenceOperation().getText()
                + " keys (" + keys + ")");
    }

    private boolean projectsToStored(Signature signature, Parameter parameter, String type) {
        if (tables.containsKey(signature.source().domain() + "/" + parameter.type())) return false;
        return takes(signature.source(), type, parameter.type()).stream().anyMatch(mapping -> mapping.Identifier().size() == 2);
    }

    private void rewriteRepository(AppSource source, Signature signature, AppParser.ScopeModifierContext modifier)
            throws CannotConvert {
        requireSignature(signature);
        String type;
        String namedIndex = null;
        String response = null;
        String foreignType = null;
        var keys = new ArrayList<Key>();
        if (modifier instanceof AppParser.RepositoryModifierContext lookup) {
            for (var target : lookup.repositoryTarget()) keys.add(lookupKey(target));
            type = keys.getFirst().type();
            response = NameUtil.normalizeParticipantReference(lookup.qualifiedName().getText());
        } else if (modifier instanceof AppParser.RepositoryByIndexModifierContext indexed) {
            type = indexed.Identifier(0).getText();
            namedIndex = indexed.Identifier(1).getText();
        } else if (modifier instanceof AppParser.RepositoryByForeignTypeModifierContext foreign) {
            type = foreign.Identifier(0).getText();
            foreignType = foreign.Identifier(1).getText();
        } else {
            type = ((AppParser.RepositoryByTypeModifierContext) modifier).Identifier().getText();
        }
        Parameter result = resolveResult(signature, response, type);
        if (response != null && response.contains(".")) {
            response = result.name() + response.substring(response.indexOf('.'));
        } else {
            var alias = response;
            response = alias != null && result.aliases().contains(alias) && !alias.equals(result.type())
                    && !alias.equals(NameUtil.participantName(result.type(), result.dimension()))
                    ? alias : result.name();
        }
        var table = closest(tables.getOrDefault(source.domain() + "/" + type, List.of()), source.file(),
                tableCandidate -> tableCandidate.source().file());
        if (table == null)
            throw unsupported("QUERY_TABLE_UNKNOWN", "No unique APP table mapping for " + type + " was found.");
        if (keys.isEmpty()) {
            String foreignPrefix = foreignType == null ? null : foreignType + ".";
            var paths = foreignPrefix != null ? table.indexes().values().stream().filter(index -> index.stream()
                    .anyMatch(path -> path.startsWith(foreignPrefix))).findFirst().orElse(List.of())
                    : namedIndex == null ? table.primary() : table.indexes().getOrDefault(namedIndex, List.of());
            if (paths.isEmpty()) throw unsupported("QUERY_IMPLICIT_KEYS", "Could not resolve the inferred key columns.");
            for (String path : paths) keys.add(new Key(0, type, path));
        }
        if (keys.stream().anyMatch(key -> !key.type().equals(type) || key.path().contains(".")))
            throw unsupported("QUERY_COMPLEX_KEYS", "Query keys require scalar columns on one stored result type.");
        var columns = keys.stream().map(Key::path).toList();
        if (!leadingColumns(table.primary(), columns) && table.indexes().values().stream()
                .noneMatch(index -> leadingColumns(index, columns)))
            throw unsupported("QUERY_INDEX_PREFIX", "Existing equality keys do not cover the leading columns of an APP key or index.");

        var predicates = new ArrayList<String>();
        boolean arrayOnly = signature.parameters().size() == 1 && result.dimension() == 1
                && signature.parameters().getFirst().equals(result);
        if (arrayOnly) {
            if (signature.definition() == null) {
                throw unsupported("QUERY_ARRAY_KEYS", "The built-in query reads each pre-keyed row of a participant array.");
            }
            var provider = arrayProvider(signature, type, columns);
            for (String column : columns) predicates.add(column + " == " + provider.reference(column));
            var old = providers.putIfAbsent(signature.definition(), provider.type());
            if (old != null && !old.equals(provider.type()))
                throw unsupported("QUERY_ARRAY_PROVIDER", "This signature needs different providers in different APP bindings.");
            if (old == null) {
                Token first = ParticipantNames.parameters(signature.definition()).getFirst().getStart();
                int offset = RepairDiagnostic.utf16Offset(first);
                addEdit(signature.source().file(), new Edit(offset, offset, provider.type() + ", "));
            }
        } else {
            for (var key : keys) {
                var param = indexedParameter(signature, key.index());
                if (param.dimension() != 0)
                    throw unsupported("QUERY_ARRAY_KEYS", "The declaration reads each pre-keyed row of a participant array.");
                String path = mappedQueryPath(signature, param, type, key.path());
                predicates.add(key.path() + " == " + param.name() + "." + path);
            }
        }
        Token close = null;
        for (int i = 0; i < modifier.getChildCount(); i++) {
            if (")".equals(modifier.getChild(i).getText())) {
                close = ((org.antlr.v4.runtime.tree.TerminalNode) modifier.getChild(i)).getSymbol();
                break;
            }
        }
        if (close == null) throw new IllegalStateException("Repository modifier has no closing token.");
        replace(source.file(), modifier.getStart(), close, "repository " + response + " where ("
                + String.join(" and ", predicates) + ")");
    }

    private static boolean leadingColumns(List<String> index, List<String> columns) {
        return index.size() >= columns.size() && Set.copyOf(columns).size() == columns.size()
                && Set.copyOf(index.subList(0, columns.size())).equals(Set.copyOf(columns));
    }

    private static Parameter resolveResult(Signature signature, String response, String type) throws CannotConvert {
        if (response != null) {
            String root = response.split("\\.", 2)[0];
            var exact = signature.parameters().stream().filter(param -> param.aliases().contains(root)).toList();
            if (exact.size() == 1) return exact.getFirst();
        }
        var typed = signature.parameters().stream().filter(param -> type.equals(param.type())).toList();
        var collections = typed.stream().filter(param -> param.dimension() == 1).toList();
        if (collections.size() == 1 && (response == null || typed.size() == 1)) return collections.getFirst();
        if (typed.size() == 1 && (response == null || typed.getFirst().aliases().contains(response))) return typed.getFirst();
        throw unsupported("QUERY_RESULT_UNKNOWN", "The result does not identify one participant in the signature.");
    }

    private String mappedQueryPath(Signature signature, Parameter parameter, String type, String path) throws CannotConvert {
        if (parameter.type().equals(type)) return path;
        var paths = new HashSet<String>();
        for (var mapping : takes(signature.source(), parameter.type(), type)) {
            String mapped = takeFields(mapping, List.of(path)).get(path);
            if (mapped != null) paths.add(mapped);
        }
        for (var mapping : takes(signature.source(), type, parameter.type())) {
            if (mapping.Identifier().size() != 2) continue;
            if (mapping.mapBody() == null) {
                paths.add(path);
                continue;
            }
            for (var entry : mapping.mapBody().mapDeclaration()) {
                if (entry.takeall() != null || entry.mapsame() != null) paths.add(path);
                if (entry.mapfield() != null && entry.mapfield().Identifier(1).getText().equals(path))
                    paths.add(entry.mapfield().Identifier(0).getText());
            }
        }
        if (paths.size() == 1) return paths.iterator().next();
        throw unsupported("QUERY_KEY_MAPPING", "Could not bind the existing key to the indexed parameter's type.");
    }

    private record Provider(String type, String name, Map<String, String> fields) {
        String reference(String column) { return name + "." + fields.get(column); }
    }

    private Provider arrayProvider(Signature signature, String resultType, List<String> columns) throws CannotConvert {
        String service = signature.definition().Identifier().getText();
        var names = participantNames(signature.source());
        var candidates = new ArrayList<Provider>();
        for (var mapping : takes(signature.source(), null, resultType)) {
            var fields = takeFields(mapping, columns);
            if (fields.size() != columns.size() || mapping.Identifier().size() != 2) continue;
            String type = mapping.Identifier(0).getText();
            if (type.equals(resultType)) continue;
            var provider = new Provider(type, names.name(signature.source().domain(), new ParticipantNames.Shape(type, 0, false)), fields);
            if (!candidates.contains(provider)) candidates.add(provider);
        }
        boolean hasCallers = false;
        for (var source : spp) {
            if (!source.domain().equals(signature.source().domain())) continue;
            for (var scenario : descendants(source.program(), SppParser.ScenarioContext.class)) {
                for (var call : descendants(scenario.scenarioDeclaration(), SppParser.AtomiccallContext.class)) {
                    if (call.Identifier() == null || !call.Identifier().getText().equals(service)
                            || !signature.equals(findSignature(source.domain(), source.file(), service))) continue;
                    hasCallers = true;
                    if (call.parameters() != null) {
                        throw unsupported("QUERY_ARRAY_EXPLICIT_CALL", "Adding a provider would change an explicit scenario call or a pre-keyed array.");
                    }
                    var caller = ParticipantNames.parameters(scenario.serviceDefinition()).stream()
                            .map(param -> parameter(names, source.domain(), param)).toList();
                    candidates.removeIf(provider -> caller.stream().filter(param -> param.dimension() == 0
                            && param.type().equals(provider.type()) && param.aliases().contains(provider.name())).count() != 1);
                }
            }
        }
        if (!hasCallers || candidates.size() != 1) {
            throw unsupported("QUERY_ARRAY_PROVIDER", "Could not establish a single take-mapped scalar provider for every implicit scenario call.");
        }
        return candidates.getFirst();
    }

    private List<SppParser.ActasContext> takes(SppSource source, String provider, String result) {
        var mappings = new ArrayList<SppParser.ActasContext>();
        for (var file : spp) {
            if (!file.domain().equals(source.domain())) continue;
            for (var unit : file.program().compilationUnits().compilationUnit()) {
                var take = unit.actas();
                if (take == null || !take.Identifier().getLast().getText().equals(result)) continue;
                if (provider == null || take.Identifier(0).getText().equals(provider)) mappings.add(take);
            }
        }
        return mappings;
    }

    private static Map<String, String> takeFields(SppParser.ActasContext take, List<String> columns) {
        var fields = new HashMap<String, String>();
        if (take.mapBody() == null) return fields;
        for (var entry : take.mapBody().mapDeclaration()) {
            if (entry.mapsame() != null || entry.takeall() != null) {
                for (String column : columns) fields.putIfAbsent(column, column);
            }
            if (entry.mapfield() != null && columns.contains(entry.mapfield().Identifier(0).getText())) {
                fields.put(entry.mapfield().Identifier(0).getText(), entry.mapfield().Identifier(1).getText());
            }
        }
        return fields;
    }

    private static Key lookupKey(AppParser.RepositoryTargetContext target) throws CannotConvert {
        if (target instanceof AppParser.ArgumentRepositoryTargetContext argument)
            return parseKey(argument.IntegerLiteral().getText(), argument.qualifiedName().getText());
        throw unsupported("PLATFORM_OR_SINGLETON", "This platform or singleton identity uses a compatibility form.");
    }

    private static Key parseKey(String index, String reference) throws CannotConvert {
        var path = reference.split("\\.", 2);
        if (path.length != 2) throw unsupported("ARGUMENT_PATH", "Expected a type and a field path.");
        try { return new Key(Integer.parseInt(index), path[0], path[1]); }
        catch (NumberFormatException invalid) { throw unsupported("ARGUMENT_INDEX", "Invalid legacy argument index."); }
    }

    private static String namedKey(Signature signature, AppParser.RepositoryTargetContext target) throws CannotConvert {
        return namedKey(signature, lookupKey(target));
    }

    private static String namedKey(Signature signature, Key key) throws CannotConvert {
        var param = indexedParameter(signature, key.index());
        if (!param.type().equals(key.type()))
            throw unsupported("ARGUMENT_TYPE", "Legacy target type does not match the indexed signature parameter.");
        return param.name() + "." + key.path();
    }

    private static Parameter indexedParameter(Signature signature, int index) throws CannotConvert {
        requireSignature(signature);
        if (index < 0 || index >= signature.parameters().size())
            throw unsupported("ARGUMENT_INDEX", "Legacy argument index is outside the signature.");
        return signature.parameters().get(index);
    }

    private static void requireSignature(Signature signature) throws CannotConvert {
        if (signature == null)
            throw unsupported("SIGNATURE_UNKNOWN", "No unique source SPP or standard CRUD signature was found.");
    }

    private Signature findSignature(AppSource source, String service) {
        var signature = findSignature(source.domain(), source.file(), service);
        if (signature != null || signatures.containsKey(source.domain() + "/" + service)) return signature;
        for (String operation : List.of("find", "insert", "update", "delete", "create")) {
            if (!service.startsWith(operation) || service.length() == operation.length()) continue;
            String type = service.substring(operation.length());
            var candidates = spp.stream().filter(candidate -> candidate.domain().equals(source.domain()))
                    .sorted(Comparator.comparingInt((SppSource candidate) -> proximity(source.file(), candidate.file())).reversed())
                    .toList();
            if (candidates.isEmpty()) return null;
            if (!tables.containsKey(source.domain() + "/" + type)
                    && candidates.stream().noneMatch(candidate -> declaresType(candidate, type))) continue;
            var file = candidates.stream().filter(candidate -> declaresType(candidate, type)
                    && proximity(source.file(), candidate.file()) == proximity(source.file(), candidates.getFirst().file()))
                    .findFirst().orElse(candidates.getFirst());
            var actual = operation.equals("create") ? standardParameter(participantNames(file), file.domain(),
                    new ParticipantNames.Shape(type, 0, false)) : standardCrudParameter(source, service, type, candidates);
            return actual == null ? null : new Signature(file, null, List.of(actual));
        }
        return null;
    }

    private Parameter standardCrudParameter(AppSource source, String service, String type, List<SppSource> files) {
        var shapes = new HashSet<ParticipantNames.Shape>();
        int nearest = proximity(source.file(), files.getFirst().file());
        for (var file : files) {
            if (proximity(source.file(), file.file()) != nearest) break;
            var names = participantNames(file);
            for (var scenario : descendants(file.program(), SppParser.ScenarioContext.class)) {
                var parameters = ParticipantNames.parameters(scenario.serviceDefinition()).stream()
                        .map(param -> parameter(names, file.domain(), param)).toList();
                for (var call : descendants(scenario.scenarioDeclaration(), SppParser.AtomiccallContext.class)) {
                    if (call.Identifier() == null || !call.Identifier().getText().equals(service)) continue;
                    String argument = call.parameters() == null ? null
                            : NameUtil.normalizeParticipantReference(call.parameters().getText());
                    var matches = parameters.stream().filter(param -> argument == null
                            ? param.type().equals(type) : param.aliases().contains(argument)).toList();
                    if (matches.size() == 1) {
                        var actual = matches.getFirst();
                        shapes.add(new ParticipantNames.Shape(actual.type(), actual.dimension(), false));
                    }
                }
            }
        }
        if (shapes.size() > 1) return null;
        var shape = shapes.isEmpty() ? new ParticipantNames.Shape(type, 0, false) : shapes.iterator().next();
        return standardParameter(participantNames(files.getFirst()), source.domain(), shape);
    }

    private static Parameter standardParameter(ParticipantNames names, String domain, ParticipantNames.Shape shape) {
        String name = names.name(domain, shape);
        var aliases = new HashSet<>(List.of(name, shape.legacy(), NameUtil.firstToLowerCase(shape.legacy(), true)));
        return new Parameter(shape.type(), shape.dimensions(), name, aliases);
    }

    private static boolean declaresType(SppSource file, String type) {
        return file.program().compilationUnits().compilationUnit().stream().anyMatch(unit ->
                unit.role() != null && unit.role().Identifier().getText().equals(type)
                || unit.entity() != null && unit.entity().Identifier().getText().equals(type));
    }

    private Signature findSignature(String domain, Path file, String service) {
        return closest(signatures.getOrDefault(domain + "/" + service, List.of()), file, signature -> signature.source().file());
    }

    private static <T> T closest(List<T> candidates, Path file, java.util.function.Function<T, Path> source) {
        int best = -1;
        T match = null;
        for (var candidate : candidates) {
            int rank = proximity(file, source.apply(candidate));
            if (rank > best) { best = rank; match = candidate; }
            else if (rank == best && !candidate.equals(match)) match = null;
        }
        return match;
    }

    private static int proximity(Path source, Path candidate) {
        var common = source.getParent();
        while (common != null && !candidate.startsWith(common)) common = common.getParent();
        return common == null ? 0 : common.getNameCount();
    }

    @FunctionalInterface private interface Conversion { void run() throws CannotConvert; }

    private void convert(AppSource source, String service, Token token, String kind, Conversion conversion) {
        declarations++;
        try {
            conversion.run();
            converted.merge(kind, 1, Integer::sum);
        } catch (CannotConvert failure) {
            failure(source.file(), token, service, failure.code, failure.getMessage());
        }
    }

    private void failure(Path file, Token token, String service, String code, String reason) {
        failures.add(new Failure(root.relativize(file).toString(), token == null ? 0 : token.getLine(),
                token == null ? 0 : token.getCharPositionInLine() + 1, service, code, reason));
    }

    private void replace(Path file, ParserRuleContext old, String replacement) {
        replace(file, old.getStart(), old.getStop(), replacement);
    }

    private void replace(Path file, Token first, Token last, String replacement) {
        int start = RepairDiagnostic.utf16Offset(first);
        int end = RepairDiagnostic.utf16Offset(last) + last.getText().length();
        String oldText = first.getInputStream().getText(Interval.of(first.getStartIndex(), last.getStopIndex()));
        if (oldText.contains("//") || oldText.contains("/*")) {
            var lexer = new AppLexer(CharStreams.fromString(oldText));
            StringBuilder comments = new StringBuilder();
            for (var token : lexer.getAllTokens()) {
                if (token.getType() == AppLexer.COMMENT) comments.append(token.getText()).append(' ');
                else if (token.getType() == AppLexer.LINE_COMMENT)
                    comments.append(token.getText()).append(" ".repeat(first.getCharPositionInLine()));
            }
            replacement = comments + replacement;
        }
        addEdit(file, new Edit(start, end, replacement));
    }

    private void addEdit(Path file, Edit edit) {
        edits.computeIfAbsent(file, ignored -> new ArrayList<>()).add(edit);
    }

    private void applyEdits() throws IOException {
        for (var change : edits.entrySet()) {
            var text = new StringBuilder(Files.readString(change.getKey()));
            int next = text.length();
            for (var edit : change.getValue().stream().sorted(Comparator.comparingInt(Edit::start).reversed()).toList()) {
                if (edit.end() > next) throw new IllegalStateException("Overlapping migration edits for " + change.getKey());
                text.replace(edit.start(), edit.end(), edit.replacement());
                next = edit.start();
            }
            Files.writeString(change.getKey(), text);
        }
    }

    private static <T> List<T> descendants(ParseTree root, Class<T> type) {
        var values = new ArrayList<T>();
        collect(root, type, values);
        return values;
    }

    private static <T> void collect(ParseTree root, Class<T> type, List<T> values) {
        if (type.isInstance(root)) values.add(type.cast(root));
        for (int i = 0; i < root.getChildCount(); i++) collect(root.getChild(i), type, values);
    }

    private static final class CannotConvert extends Exception {
        private final String code;
        private CannotConvert(String code, String message) { super(message); this.code = code; }
    }

    private static CannotConvert unsupported(String code, String message) { return new CannotConvert(code, message); }
}
