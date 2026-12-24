package com.servpp.sdk.editor;

import com.servpp.lang.ParticipantNames;
import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.lint.RedundancyLint;
import com.servpp.lang.lint.RepairDiagnostic;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SymbolKind;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Predicate;
import java.util.HashSet;
import java.util.Set;
import org.eclipse.lsp4j.Location;

public final class ProjectAnalysis {
    private final Map<String, DocumentAnalysis> documents = new LinkedHashMap<>();
    private final List<SourceSymbol> allSymbols;
    private final List<SourceSymbol> effectiveSymbols;
    private final String physicalProfile;
    private final String environment;
    /** The compiler's own naming rules (domain-wide short names), loaded from every well-formed business source. */
    private final ParticipantNames names = new ParticipantNames();
    /**
     * Bounds on one references request, which holds the single editor worker. The time limit is the real guarantee:
     * a bound name costs from about 20 microseconds (small files) to a few hundred (one file of hundreds of KB), so a
     * count alone cannot bound the time. Measured: 1000 files and 30000 candidates take 0.6 to 1.3 s on a 2.2 GHz Zen 1
     * core, so 5 s leaves room for a loaded machine. The name limit stops runaway requests early. Tests lower both.
     */
    static final int DEFAULT_REFERENCE_LIMIT = 100_000;
    static final long DEFAULT_REFERENCE_NANOS = 5_000_000_000L;
    static volatile int referenceLimit = DEFAULT_REFERENCE_LIMIT;
    static volatile long referenceNanos = DEFAULT_REFERENCE_NANOS;
    private final Map<String, List<SourceSymbol>> symbolsByUri = new java.util.HashMap<>();
    private final Map<String, List<SourceSymbol>> topLevelByName = new java.util.HashMap<>();
    private final Map<String, List<SourceSymbol>> servicesByName = new java.util.HashMap<>();
    private final Map<SourceSymbol, List<SourceSymbol>> membersByOwner = new java.util.HashMap<>();

    /** What resolve() asks of one file again and again: its declarations by token, its variables by name, its APP service bodies. */
    private record FileIndex(Map<Integer, SourceSymbol> declarations, List<SourceSymbol> services, int[] serviceStarts,
                             Map<SourceSymbol, Map<String, List<SourceSymbol>>> variables, List<SourceSymbol> implementations) {
        /** The service whose text holds the token (parameters and locals are only visible inside their service). */
        SourceSymbol serviceAt(int tokenIndex) {
            int at = java.util.Arrays.binarySearch(serviceStarts, tokenIndex);
            int index = at >= 0 ? at : -at - 2;
            if (index < 0) return null;
            SourceSymbol service = services.get(index);
            return tokenIndex <= service.context().getStop().getTokenIndex() ? service : null;
        }
    }
    private final Map<String, FileIndex> fileIndexes = new java.util.HashMap<>();

    /** A references request that would resolve more candidate names than the limit allows. */
    public static final class ReferenceLimitExceeded extends IllegalStateException {
        private final int limit;
        private final long seconds;
        ReferenceLimitExceeded(int limit, long seconds) { super("Too many reference candidates."); this.limit = limit; this.seconds = seconds; }
        public int limit() { return limit; }
        /** Positive when the request ran out of time rather than names. */
        public long seconds() { return seconds; }
    }

    /** The parameter a short name stands for, where it comes from and the service it belongs to. */
    public record ShortNameInfo(SourceSymbol parameter, String shortName, String service) { }

    public ProjectAnalysis(Collection<SourceDocument> sources) {
        this(sources, "", System.getProperty("spp.environment", "develop"));
    }

    public ProjectAnalysis(Collection<SourceDocument> sources, String physicalProfile, String environment) {
        this.physicalProfile = physicalProfile;
        this.environment = environment;
        for (SourceDocument source : sources) documents.put(source.uri(), new DocumentAnalysis(source));
        // Editor files are often half typed: only a tree that ParticipantNames can read without a null is given to it.
        for (DocumentAnalysis analysis : documents.values())
            if (analysis.document().tree() instanceof SppParser.ProgramContext program && readable(program)) names.add(program);
        List<SourceSymbol> raw = documents.values().stream().flatMap(document -> document.symbols().stream()).toList();
        List<SourceSymbol> normalized = new ArrayList<>();
        for (SourceSymbol symbol : raw) {
            SourceSymbol normalizedSymbol = symbol;
            if (symbol.owner() != null && symbol.owner().type().equals("mapping")) {
                var owners = raw.stream().filter(candidate -> candidate.owner() == null && isType(candidate)
                        && candidate.domain().equals(symbol.domain()) && candidate.name().equals(symbol.owner().name())).toList();
                if (owners.size() == 1) {
                    String name = symbol.name();
                    if (symbol.implicit() && owners.get(0).type().equals("Role"))
                        name = com.servpp.lang.general.NameUtil.firstToLowerCase(name, true);
                    normalizedSymbol = new SourceSymbol(symbol.document(), name, symbol.type(), symbol.kind(), owners.get(0),
                            symbol.nameToken(), symbol.context(), symbol.visibility(), symbol.implicit(), symbol.type() + " " + name);
                }
            }
            normalized.add(normalizedSymbol);
        }
        allSymbols = List.copyOf(normalized);
        effectiveSymbols = allSymbols.stream().filter(this::active).toList();
        // Lookup tables, built once: resolve() must not scan every symbol of the project for each name it binds.
        for (SourceSymbol symbol : allSymbols) symbolsByUri.computeIfAbsent(symbol.document().uri(), unused -> new ArrayList<>()).add(symbol);
        for (DocumentAnalysis analysis : documents.values()) {
            String uri = analysis.document().uri();
            Map<Integer, SourceSymbol> declarations = new java.util.HashMap<>();
            for (SourceSymbol symbol : symbolsByUri.getOrDefault(uri, List.of()))
                if (!symbol.implicit()) declarations.putIfAbsent(symbol.nameToken().getTokenIndex(), symbol);
            Map<SourceSymbol, Map<String, List<SourceSymbol>>> variables = new java.util.IdentityHashMap<>();
            List<SourceSymbol> implementations = new ArrayList<>();
            List<SourceSymbol> services = new ArrayList<>();
            for (SourceSymbol symbol : analysis.symbols()) {
                if (symbol.type().equals("implementation")) implementations.add(symbol);
                if (symbol.type().equals("service") && symbol.owner() == null && symbol.context().getStop() != null) services.add(symbol);
                if (symbol.kind() != SymbolKind.Variable || symbol.owner() == null) continue;
                var byName = variables.computeIfAbsent(symbol.owner(), unused -> new java.util.HashMap<>());
                byName.computeIfAbsent(symbol.name(), unused -> new ArrayList<>()).add(symbol);
                String shortName = shortName(symbol);
                if (shortName != null && !shortName.equals(symbol.name()))
                    byName.computeIfAbsent(shortName, unused -> new ArrayList<>()).add(symbol);
            }
            services.sort(Comparator.comparingInt(symbol -> symbol.context().getStart().getTokenIndex()));
            fileIndexes.put(uri, new FileIndex(declarations, services,
                    services.stream().mapToInt(symbol -> symbol.context().getStart().getTokenIndex()).toArray(), variables, implementations));
        }
        for (SourceSymbol symbol : effectiveSymbols) {
            if (symbol.owner() != null) membersByOwner.computeIfAbsent(symbol.owner(), unused -> new ArrayList<>()).add(symbol);
            else {
                topLevelByName.computeIfAbsent(key(symbol.domain(), symbol.name()), unused -> new ArrayList<>()).add(symbol);
                if (isService(symbol)) servicesByName.computeIfAbsent(key(symbol.domain(),
                        com.servpp.lang.general.NameUtil.firstToLowerCase(symbol.name(), false)), unused -> new ArrayList<>()).add(symbol);
            }
        }
    }

    private Map<String, List<Diagnostic>> lint;

    List<Diagnostic> diagnostics(String uri) {
        if (lint == null) {
            var sources = documents.values().stream().map(DocumentAnalysis::document)
                    .filter(d -> d.problems().isEmpty())
                    .filter(d -> !d.uri().endsWith(".phy") || com.servpp.lang.general.PhysicalProfiles.matches(
                            java.nio.file.Path.of(java.net.URI.create(d.uri())).getFileName().toString(), physicalProfile))
                    .map(d -> new RedundancyLint.Source(d.uri(), d.tree())).toList();
            lint = new LinkedHashMap<>();
            for (var analysis : documents.values()) {
                var doc = analysis.document();
                for (var problem : doc.problems()) {
                    var start = problem.range().getStart();
                    var payload = RepairDiagnostic.error("SPP_SYNTAX_ERROR", doc.uri(),
                            start.getLine() + 1, start.getCharacter() + 1, problem.message(), "Correct the syntax at the reported token.");
                    var diagnostic = new Diagnostic(problem.range(), problem.message(), DiagnosticSeverity.Error, "spp");
                    diagnostic.setCode(payload.code());
                    diagnostic.setData(payload);
                    lint.computeIfAbsent(doc.uri(), unused -> new ArrayList<>()).add(diagnostic);
                }
            }
            RedundancyLint.analyze(sources, (domain, finding) -> {
                var payload = RepairDiagnostic.warning(domain, finding, false);
                var diagnostic = new Diagnostic(document(finding.path()).range(finding.token()),
                        finding.message(), DiagnosticSeverity.Warning, "spp");
                diagnostic.setData(payload);
                diagnostic.setRelatedInformation(payload.relatedLocations().stream().map(loc -> {
                    var target = document(loc.file());
                    int start = target.offset(new Position(loc.line() - 1, 0));
                    var position = target.position(target.text().offsetByCodePoints(start, loc.column() - 1));
                    return new org.eclipse.lsp4j.DiagnosticRelatedInformation(new org.eclipse.lsp4j.Location(
                            loc.file(), new org.eclipse.lsp4j.Range(position, position)), "Related edit");
                }).toList());
                diagnostic.setCode(payload.code());
                lint.computeIfAbsent(finding.path(), unused -> new ArrayList<>()).add(diagnostic);
            });
            for (var entries : lint.values()) entries.sort(Comparator
                    .comparingInt((Diagnostic d) -> d.getSeverity().getValue())
                    .thenComparing(d -> d.getCode().getLeft())
                    .thenComparingInt(d -> d.getRange().getStart().getLine())
                    .thenComparingInt(d -> d.getRange().getStart().getCharacter()));
        }
        return lint.getOrDefault(uri, List.of());
    }

    /** Counts reads of the whole-project symbol list: a guard test checks that a references request makes none per candidate. */
    static final java.util.concurrent.atomic.AtomicLong WHOLE_PROJECT_SYMBOL_READS = new java.util.concurrent.atomic.AtomicLong();

    public List<SourceSymbol> symbols() {
        WHOLE_PROJECT_SYMBOL_READS.incrementAndGet();
        return effectiveSymbols;
    }

    public SourceDocument document(String uri) { return documents.containsKey(uri) ? documents.get(uri).document() : null; }
    public List<DocumentAnalysis.Mapping> documentMappings(String uri) {
        return documents.containsKey(uri) ? documents.get(uri).mappings() : List.of();
    }

    public boolean active(SourceSymbol symbol) {
        String filename = java.nio.file.Path.of(java.net.URI.create(symbol.document().uri())).getFileName().toString();
        return (!filename.endsWith(".phy") || com.servpp.lang.general.PhysicalProfiles.matches(filename, physicalProfile))
                && (symbol.environment().isEmpty() || symbol.environment().equals(environment));
    }

    public List<SourceSymbol> documentSymbols(String uri) {
        DocumentAnalysis document = documents.get(uri);
        return document == null ? List.of() : symbolsByUri.getOrDefault(uri, List.of());
    }

    public List<SourceSymbol> resolve(String uri, Position position) {
        DocumentAnalysis analysis = documents.get(uri);
        if (analysis == null) return List.of();
        return resolve(analysis, analysis.document().identifierAt(position));
    }

    private List<SourceSymbol> resolve(DocumentAnalysis analysis, Token token) {
        if (token == null) return List.of();
        String uri = analysis.document().uri();
        SourceSymbol declared = fileIndexes.get(uri).declarations().get(token.getTokenIndex());
        if (declared != null) return List.of(declared);
        ParseTree leaf = analysis.nodeFor(token);
        if (leaf == null) return List.of();
        String domain = analysis.document().domain();
        for (ParseTree ancestor = leaf.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
            if (ancestor instanceof SppParser.QualifiedNameContext || ancestor instanceof AppParser.QualifiedNameContext)
                return resolvePath(analysis, (ParserRuleContext) ancestor, token);
            if (ancestor instanceof SppParser.EntitytypeContext || ancestor instanceof SppParser.RoletypeContext
                    || ancestor instanceof SppParser.ParticipantConstructionContext)
                return topLevel(domain, token.getText(), ProjectAnalysis::isType);
            if (ancestor instanceof SppParser.ShortNamesContext && ancestor.getParent() instanceof ParserRuleContext declaration) {
                String type = declaration instanceof SppParser.RoleContext role && role.Identifier() != null ? role.Identifier().getText()
                        : declaration instanceof SppParser.EntityContext entity && entity.Identifier() != null ? entity.Identifier().getText() : null;
                return type == null ? List.of() : topLevel(domain, type, ProjectAnalysis::isType);
            }
            if (ancestor instanceof SppParser.ReadKeyContext key && key.Identifier() != null
                    && key.Identifier().getSymbol().getTokenIndex() == token.getTokenIndex())
                return participantTypes(locals(analysis, token.getText(), token.getTokenIndex()));
            if (ancestor instanceof SppParser.MapfieldContext field)
                return resolveMapping(analysis, field, token);
            if (ancestor instanceof SppParser.AtomiccallContext call && call.Identifier() != null
                    && call.Identifier().getSymbol().getTokenIndex() == token.getTokenIndex())
                return serviceTargets(domain, token.getText());
            if (ancestor instanceof AppParser.ScopeItemIdentifierContext
                    || ancestor instanceof AppParser.InterceptionHookContext
                    || ancestor instanceof AppParser.InterceptionTargetsContext)
                return serviceTargets(domain, token.getText());
            if (ancestor instanceof AppParser.LocalServiceBindingContext binding && binding.Identifier() != null
                    && binding.Identifier().getSymbol().getTokenIndex() == token.getTokenIndex())
                return serviceTargets(domain, token.getText());
            if (ancestor instanceof AppParser.ServiceContext implementation
                    && implementation.Identifier().getSymbol().getTokenIndex() != token.getTokenIndex()) break;
            if (ancestor instanceof AppParser.TablesContext tables
                    && tables.Identifier().getSymbol().getTokenIndex() == token.getTokenIndex())
                return topLevel(domain, token.getText(), ProjectAnalysis::isType);
            if (ancestor instanceof AppParser.IdentifyItemContext)
                return topLevel(domain, token.getText(), ProjectAnalysis::isType);
            if (ancestor instanceof AppParser.ForeignKeyReferencesContext)
                return topLevel(domain, token.getText(), symbol -> symbol.type().equals("table"));
            if (ancestor instanceof AppParser.ExtendsHeadersContext)
                return topLevel(domain, token.getText(), symbol -> symbol.type().equals("header"));
            if (ancestor instanceof SppParser.ActasContext)
                return topLevel(domain, token.getText(), ProjectAnalysis::isType);
        }
        return List.of();
    }

    public String implicitDescription(String uri, Position position) {
        DocumentAnalysis analysis = documents.get(uri);
        if (analysis == null) return "";
        Token token = analysis.document().identifierAt(position);
        if (token == null) return "";
        ParseTree leaf = analysis.nodeFor(token);
        for (ParseTree ancestor = leaf; ancestor != null; ancestor = ancestor.getParent()) {
            if (ancestor instanceof SppParser.RoletypeContext && java.util.Set.of("ResultInfo", "FailureInfo").contains(token.getText()))
                return "Implicit S++ system participant " + token.getText() + ". No explicit source definition exists.";
            if (isServiceReference(ancestor, token)) {
                String domain = analysis.document().domain();
                if (!services(domain, token.getText()).isEmpty()) return "";
                List<SourceSymbol> participants = implicitParticipants(domain, token.getText());
                if (participants.size() != 1) return "";
                SourceSymbol participant = participants.get(0);
                String method = com.servpp.lang.general.NameUtil.firstToLowerCase(token.getText(), true);
                String operation = method.substring(0, method.length() - participant.name().length());
                String effect = switch (operation) {
                    case "find" -> "Load facts into the existing participant by its storage identity; set identified.";
                    case "insert" -> "Insert the participant's own stored facts.";
                    case "update" -> "Update the participant's own stored facts.";
                    default -> "Delete the participant's own stored record.";
                };
                return "S++ built-in (implicit) service: " + token.getText() + "(" + participant.name() + ")"
                        + "\ndomain " + domain + "\n" + effect
                        + "\nSingle participants and collections use the same service name."
                        + "\nThe compiler validates participant arguments and APP/PHY storage binding."
                        + "\nGo to Definition/Declaration opens the participant type that supplies this service."
                        + "\n" + participant.document().uri() + ":" + (participant.selectionRange().getStart().getLine() + 1);
            }
        }
        return "";
    }

    private static boolean isServiceReference(ParseTree node, Token token) {
        return node instanceof SppParser.AtomiccallContext call && call.Identifier() != null
                && call.Identifier().getSymbol().getTokenIndex() == token.getTokenIndex()
                || node instanceof AppParser.ScopeItemIdentifierContext
                || node instanceof AppParser.InterceptionHookContext
                || node instanceof AppParser.InterceptionTargetsContext
                || node instanceof AppParser.LocalServiceBindingContext binding && binding.Identifier() != null
                && binding.Identifier().getSymbol().getTokenIndex() == token.getTokenIndex();
    }

    private List<SourceSymbol> serviceTargets(String domain, String name) {
        List<SourceSymbol> explicit = services(domain, name);
        return explicit.isEmpty() ? implicitParticipants(domain, name) : explicit;
    }

    private List<SourceSymbol> implicitParticipants(String domain, String name) {
        String method = com.servpp.lang.general.NameUtil.firstToLowerCase(name, true);
        for (String operation : List.of("find", "insert", "update", "delete")) {
            if (!method.startsWith(operation)) continue;
            String participant = method.substring(operation.length());
            if (java.util.Set.of("ResultInfo", "FailureInfo").contains(participant)) return List.of();
            List<SourceSymbol> matches = topLevel(domain, participant,
                    symbol -> symbol.kind() == SymbolKind.Class || symbol.kind() == SymbolKind.Interface);
            // An ambiguous participant cannot supply a unique implicit service.
            return matches.size() == 1 ? matches : List.of();
        }
        return List.of();
    }

    private List<SourceSymbol> resolvePath(DocumentAnalysis analysis, ParserRuleContext path, Token token) {
        ParseTree parent = path.getParent();
        if (parent instanceof AppParser.LocalServiceBindingContext || parent instanceof AppParser.ExampleRestartContext
                || parent instanceof AppParser.NumericTypeNameContext || parent instanceof AppParser.PhyNumericBindingContext)
            return List.of();
        if (parent instanceof AppParser.PhyNumericRuleContext)
            for (int child = 1; child < parent.getChildCount(); child++)
                if (parent.getChild(child) == path && parent.getChild(child - 1).getText().equals("using")) return List.of();
        List<Token> parts = new ArrayList<>();
        identifiers(path, parts);
        int selected = -1;
        for (int part = 0; part < parts.size(); part++)
            if (parts.get(part).getTokenIndex() == token.getTokenIndex()) selected = part;
        if (selected < 0 || parts.isEmpty()) return List.of();
        String domain = analysis.document().domain();
        String first = segmentName(analysis.document(), parts.get(0));
        if (path.getParent() instanceof SppParser.EntityContext entity && entity.qualifiedName() == path) {
            if (parts.size() != 2) return List.of();
            return selected == 0 ? topLevel(first, first, symbol -> symbol.kind() == SymbolKind.Namespace)
                    : topLevel(first, parts.get(1).getText(), ProjectAnalysis::isType);
        }
        List<SourceSymbol> current = locals(analysis, first, token.getTokenIndex());
        if (selected == 0) current = participantTypes(current);
        if (current.isEmpty()) current = topLevel(domain, first,
                symbol -> isType(symbol) || symbol.kind() == SymbolKind.Constant);
        for (int part = 1; part <= selected; part++) {
            List<SourceSymbol> next = new ArrayList<>();
            String member = segmentName(analysis.document(), parts.get(part));
            for (SourceSymbol receiver : current) {
                List<SourceSymbol> owners = isType(receiver) ? List.of(receiver)
                        : topLevel(receiver.domain(), DocumentAnalysis.baseType(receiver.type()), ProjectAnalysis::isType);
                for (SourceSymbol owner : owners) {
                    List<SourceSymbol> direct = members(owner, member);
                    next.addAll(direct.isEmpty() ? inheritedMembers(owner, member, new java.util.HashSet<>()) : direct);
                }
            }
            current = next.stream().distinct().toList();
        }
        return current;
    }

    private List<SourceSymbol> locals(DocumentAnalysis analysis, String name, int tokenIndex) {
        FileIndex file = fileIndexes.get(analysis.document().uri());
        SourceSymbol enclosing = file.serviceAt(tokenIndex);
        List<SourceSymbol> found = (enclosing == null ? List.<SourceSymbol>of()
                : file.variables().getOrDefault(enclosing, Map.of()).getOrDefault(name, List.of())).stream().filter(symbol -> symbol.kind() == SymbolKind.Variable
                && named(symbol, name) && symbol.visibleAt(tokenIndex)
                && (symbol.implicit() || symbol.nameToken().getTokenIndex() <= tokenIndex)).sorted(
                Comparator.comparingInt((SourceSymbol symbol) -> symbol.visibility().getStart().getTokenIndex()).reversed())
                .toList();
        if (!found.isEmpty()) {
            ParserRuleContext scope = found.get(0).visibility();
            return found.stream().filter(symbol -> symbol.visibility() == scope).toList();
        }
        SourceSymbol implementation = file.implementations().stream().filter(symbol -> tokenIndex >= symbol.context().getStart().getTokenIndex()
                && tokenIndex <= symbol.context().getStop().getTokenIndex()).findFirst().orElse(null);
        String serviceName = implementation == null ? null : implementation.name();
        if (serviceName == null) {
            ParseTree node = analysis.nodeFor(analysis.document().token(tokenIndex));
            for (ParseTree ancestor = node; ancestor != null; ancestor = ancestor.getParent())
                if (ancestor instanceof AppParser.ScopeItemContext scope && scope.scopeItemIdentifier() != null) {
                    serviceName = scope.scopeItemIdentifier().getText();
                    break;
                }
                else if (ancestor instanceof AppParser.LocalServiceBindingContext binding && binding.Identifier() != null) {
                    serviceName = binding.Identifier().getText();
                    break;
                }
        }
        if (serviceName == null) return List.of();
        List<SourceSymbol> parameters = new ArrayList<>();
        for (SourceSymbol service : services(analysis.document().domain(), serviceName))
            for (SourceSymbol symbol : membersByOwner.getOrDefault(service, List.of()))
                if (symbol.kind() == SymbolKind.Variable && named(symbol, name)
                        && symbol.context() instanceof SppParser.ParameterDeclarationContext) parameters.add(symbol);
        return parameters;
    }

    /** A variable answers to its own name; an implicit parameter also to the short name the compiler gives it. */
    private boolean named(SourceSymbol symbol, String name) {
        return symbol.name().equals(name) || name.equals(shortName(symbol));
    }

    /** The compiler's short name of an implicit service parameter, or null for any other symbol. */
    String shortName(SourceSymbol symbol) {
        if (!symbol.implicit() || symbol.kind() != SymbolKind.Variable
                || !(symbol.context() instanceof SppParser.ParameterDeclarationContext parameter) || !shaped(parameter)) return null;
        return names.name(symbol.domain(), ParticipantNames.shape(parameter));
    }

    /** Role and entity parameters link to their type; local variables, explicit names and value types stay themselves. */
    private List<SourceSymbol> participantTypes(List<SourceSymbol> found) {
        List<SourceSymbol> result = new ArrayList<>();
        for (SourceSymbol symbol : found) {
            List<SourceSymbol> types = symbol.implicit() && symbol.kind() == SymbolKind.Variable
                    && symbol.context() instanceof SppParser.ParameterDeclarationContext parameter && parameter.type() == null
                    ? topLevel(symbol.domain(), DocumentAnalysis.baseType(symbol.type()), ProjectAnalysis::isType) : List.of();
            result.addAll(types.isEmpty() ? List.of(symbol) : types);
        }
        return result.stream().distinct().toList();
    }

    /** Whether ParticipantNames.add can read the tree: it dereferences these parts without a null check. */
    private static boolean readable(SppParser.ProgramContext program) {
        if (program.servicedomain() == null || program.servicedomain().domainname() == null
                || program.compilationUnits() == null) return false;
        for (var unit : program.compilationUnits().compilationUnit()) {
            var entity = unit.entity();
            var role = unit.role();
            if (entity == null && role == null) continue;
            var shortNames = entity == null ? role.shortNames() : entity.shortNames();
            if (shortNames == null) continue; // add() reads neither the name nor anything else of a unit without short names
            var identifier = entity == null ? role.Identifier() : entity.Identifier();
            if (identifier == null || shortNames.Identifier().isEmpty()) return false;
        }
        return true;
    }

    /** Whether ParticipantNames.shape can read the parameter without a null. */
    private static boolean shaped(SppParser.ParameterDeclarationContext parameter) {
        var type = parameter.type();
        if (type == null) return parameter.roletype() != null && parameter.roletype().Identifier() != null;
        return type.quantumNumber() != null ? type.quantumNumber().numberType() != null : type.primitiveType() != null;
    }

    private List<SourceSymbol> topLevel(String domain, String name, Predicate<SourceSymbol> predicate) {
        return topLevelByName.getOrDefault(key(domain, name), List.of()).stream().filter(predicate).toList();
    }

    private List<SourceSymbol> services(String domain, String name) {
        return servicesByName.getOrDefault(key(domain, com.servpp.lang.general.NameUtil.firstToLowerCase(name, false)), List.of());
    }

    private List<SourceSymbol> resolveMapping(DocumentAnalysis document, SppParser.MapfieldContext field, Token token) {
        var mapping = document.mappings().stream().filter(candidate -> isAncestor(candidate.context(), field)).findFirst().orElse(null);
        if (mapping == null || field.Identifier().size() < 2) return List.of();
        String target = field.Identifier(0).getText();
        String source = field.Identifier(1).getText();
        if (field.Identifier(0).getSymbol().getTokenIndex() == token.getTokenIndex()) {
            List<SourceSymbol> owners = topLevel(document.document().domain(), mapping.role(), ProjectAnalysis::isType);
            List<SourceSymbol> fields = new ArrayList<>();
            for (SourceSymbol owner : owners)
                for (SourceSymbol candidate : membersByOwner.getOrDefault(owner, List.of()))
                    if (candidate.name().equals(target)) fields.add(candidate);
            return fields;
        }
        List<SourceSymbol> result = new ArrayList<>();
        for (String performer : mapping.performers()) {
            List<SourceSymbol> types = topLevel(document.document().domain(), performer, ProjectAnalysis::isType);
            if (performer.equals(source)) result.addAll(types);
            else for (SourceSymbol type : types) result.addAll(members(type, source));
        }
        return result.stream().distinct().toList();
    }

    private List<SourceSymbol> members(SourceSymbol owner, String name) {
        return membersByOwner.getOrDefault(owner, List.of()).stream().filter(candidate -> (candidate.name().equals(name)
                || candidate.implicit() && com.servpp.lang.general.NameUtil.participantName(DocumentAnalysis.baseType(candidate.type()),
                (candidate.type().length() - candidate.type().replace("[]", "").length()) / 2).equals(name))).toList();
    }

    private List<SourceSymbol> inheritedMembers(SourceSymbol owner, String name, java.util.Set<String> visited) {
        if (!visited.add(owner.domain() + "." + owner.name())) return List.of();
        List<SourceSymbol> result = new ArrayList<>();
        for (DocumentAnalysis document : documents.values()) {
            if (!document.document().domain().equals(owner.domain())) continue;
            for (var mapping : document.mappings()) {
                if (!mapping.takeAll() || !mapping.role().equals(owner.name())) continue;
                boolean explicitlyMapped = mapping.context().mapBody().mapDeclaration().stream()
                        .filter(declaration -> declaration.mapfield() != null)
                        .anyMatch(declaration -> declaration.mapfield().Identifier().size() >= 2
                                && declaration.mapfield().Identifier(1).getText().equals(name));
                if (explicitlyMapped) continue;
                for (String performer : mapping.performers())
                    for (SourceSymbol type : topLevel(owner.domain(), performer, ProjectAnalysis::isType)) {
                        List<SourceSymbol> found = members(type, name);
                        result.addAll(found.isEmpty() ? inheritedMembers(type, name, visited) : found);
                    }
            }
        }
        return result.stream().distinct().toList();
    }

    /** The short-name parameter under the cursor (first segment of a path, or a by-key name), if there is one. */
    public ShortNameInfo shortNameAt(String uri, Position position) {
        DocumentAnalysis analysis = documents.get(uri);
        if (analysis == null) return null;
        Token token = analysis.document().identifierAt(position);
        if (token == null) return null;
        ParseTree leaf = analysis.nodeFor(token);
        if (leaf == null) return null;
        for (ParseTree ancestor = leaf.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
            String first = null;
            if (ancestor instanceof SppParser.ReadKeyContext key && key.Identifier() != null
                    && key.Identifier().getSymbol().getTokenIndex() == token.getTokenIndex()) first = token.getText();
            else if (ancestor instanceof SppParser.QualifiedNameContext || ancestor instanceof AppParser.QualifiedNameContext) {
                List<Token> parts = new ArrayList<>();
                identifiers(ancestor, parts);
                if (parts.isEmpty() || parts.get(0).getTokenIndex() != token.getTokenIndex()
                        || ancestor.getParent() instanceof SppParser.EntityContext) return null;
                first = segmentName(analysis.document(), parts.get(0));
            }
            if (first == null) continue;
            for (SourceSymbol symbol : locals(analysis, first, token.getTokenIndex())) {
                String shortName = shortName(symbol);
                if (shortName != null && shortName.equals(first)) return new ShortNameInfo(symbol, shortName, symbol.owner().name());
            }
            return null;
        }
        return null;
    }

    /**
     * Every use of the symbols under the cursor. Only tokens spelled like the target (its name, its short names,
     * its type spelling) are resolved, and resolve() decides each one: no fuzzy matching.
     */
    public List<Location> references(String uri, Position position, boolean includeDeclaration) {
        List<SourceSymbol> targets = resolve(uri, position);
        if (targets.isEmpty()) return List.of();
        Set<String> spellings = spellings(targets);
        List<Location> result = new ArrayList<>();
        int checked = 0;
        long deadline = System.nanoTime() + referenceNanos;
        for (DocumentAnalysis analysis : documents.values().stream().sorted(Comparator.comparing(d -> d.document().uri())).toList()) {
            SourceDocument document = analysis.document();
            for (Token token : document.tokens()) {
                // Only names enter resolve(); keywords and literals (int, long ...) are neither counted nor resolved.
                if (!spellings.contains(token.getText()) || !document.isName(token)) continue;
                if (++checked > referenceLimit) throw new ReferenceLimitExceeded(referenceLimit, 0);
                if (System.nanoTime() > deadline) throw new ReferenceLimitExceeded(referenceLimit, Math.max(1, referenceNanos / 1_000_000_000L));
                var range = document.range(token);
                if (!includeDeclaration && targets.stream().anyMatch(target -> !target.implicit()
                        && target.document().uri().equals(document.uri())
                        && target.nameToken().getTokenIndex() == token.getTokenIndex())) continue;
                if (resolve(analysis, token).stream().anyMatch(targets::contains))
                    result.add(new Location(document.uri(), range));
            }
        }
        result.sort(Comparator.comparing(Location::getUri)
                .thenComparingInt((Location location) -> location.getRange().getStart().getLine())
                .thenComparingInt(location -> location.getRange().getStart().getCharacter()));
        return result.stream().distinct().toList();
    }

    private Set<String> spellings(List<SourceSymbol> targets) {
        Set<String> result = new HashSet<>();
        for (SourceSymbol target : targets) {
            result.add(target.name());
            if (isType(target)) for (int dimensions = 0; dimensions <= 2; dimensions++) {
                result.add(names.name(target.domain(), new ParticipantNames.Shape(target.name(), dimensions, false)));
                result.add(com.servpp.lang.general.NameUtil.participantName(target.name(), dimensions));
            }
            if (target.kind() == SymbolKind.Variable || target.kind() == SymbolKind.Field) {
                result.add(DocumentAnalysis.baseType(target.type()));
                String shortName = shortName(target);
                if (shortName != null) result.add(shortName);
            }
        }
        for (String spelling : List.copyOf(result)) {
            if (spelling.isEmpty()) continue;
            result.add(com.servpp.lang.general.NameUtil.firstToLowerCase(spelling, false));
            result.add(com.servpp.lang.general.NameUtil.firstToLowerCase(spelling, true));
            result.add(Character.toUpperCase(spelling.charAt(0)) + spelling.substring(1));
        }
        return result;
    }

    private static String key(String domain, String name) { return domain + '\0' + name; }

    private static boolean isAncestor(ParseTree ancestor, ParseTree node) {
        for (ParseTree parent = node.getParent(); parent != null; parent = parent.getParent()) if (parent == ancestor) return true;
        return false;
    }

    private static String segmentName(SourceDocument document, Token identifier) {
        StringBuilder name = new StringBuilder(identifier.getText());
        boolean bracket = false;
        for (int tokenIndex = identifier.getTokenIndex() + 1; tokenIndex < document.tokenCount(); tokenIndex++) {
            Token token = document.token(tokenIndex);
            if (token.getChannel() != Token.DEFAULT_CHANNEL) continue;
            if (!bracket && token.getText().equals("[")) bracket = true;
            else if (bracket && token.getText().equals("]")) { name.append("Array"); bracket = false; }
            else break;
        }
        return name.toString();
    }

    private static boolean isType(SourceSymbol symbol) {
        return symbol.kind() == SymbolKind.Class || symbol.kind() == SymbolKind.Interface
                || symbol.kind() == SymbolKind.Enum || symbol.type().equals("header");
    }

    private static boolean isService(SourceSymbol symbol) { return symbol.kind() == SymbolKind.Function; }

    private static void identifiers(ParseTree tree, List<Token> tokens) {
        if (tree instanceof TerminalNode terminal) {
            Token token = terminal.getSymbol();
            if (token.getText().matches("[\\p{L}_$][\\p{L}\\p{N}_$]*")) tokens.add(token);
            return;
        }
        for (int child = 0; child < tree.getChildCount(); child++) identifiers(tree.getChild(child), tokens);
    }
}
