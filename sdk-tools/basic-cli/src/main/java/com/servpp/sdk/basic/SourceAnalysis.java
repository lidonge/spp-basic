package com.servpp.sdk.basic;

import com.servpp.generator.GeneratorUtil.SppSource;
import com.servpp.lang.antlr.SppParser.*;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Trees;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class SourceAnalysis {
    private static final Pattern CITATION = Pattern.compile("^(?:@source\\s+|source\\s*[:：]\\s*|出处\\s*[:：]\\s*)(.+)$",
            Pattern.CASE_INSENSITIVE);

    record Declaration(SppSource source, CompilationUnitContext tree) {
        List<String> documentation(ParserRuleContext context) {
            return source.compiler().documentationLines(context.getStart());
        }
    }

    record Domain(SppDomain model, List<SppSource> sources, List<Declaration> declarations) {
        List<Declaration> scenarios() {
            return declarations.stream().filter(d -> d.tree().scenario() != null).toList();
        }

        List<Declaration> atomics() {
            return declarations.stream().filter(d -> d.tree().atomicservice() != null).toList();
        }

        boolean hasParticipants() {
            return declarations.stream().anyMatch(d -> d.tree().entity() != null || d.tree().role() != null);
        }

        SppService service(String name) {
            return model.getSppClass(NameUtil.firstToLowerCase(name, false)) instanceof SppService service ? service : null;
        }

        List<Citation> citations() {
            var citations = new ArrayList<Citation>();
            for (var source : sources) {
                var seen = new java.util.HashSet<Token>();
                for (var node : Trees.getDescendants(source.tree())) {
                    if (!(node instanceof ParserRuleContext context)) continue;
                    var token = context.getStart();
                    if (token == null || context.getChildCount() == 0 || token.getTokenIndex() < 0
                            || !seen.add(token)) continue;
                    for (String text : source.compiler().documentationLines(token)) {
                        var match = CITATION.matcher(text);
                        if (match.matches() && !match.group(1).isBlank())
                            citations.add(new Citation(source.path().replace(java.io.File.separatorChar, '/'),
                                    token.getLine(), match.group(1).strip()));
                    }
                }
            }
            return citations;
        }
    }

    record Citation(String file, int line, String text) { }

    record Progress(String stage, int scenariosDefined, int scenariosWithFlow, int quantumUpdatesDefined,
                    int quantumUpdatesComplete, int atomicServicesImplemented, List<String> implementedAtomicServices,
                    List<String> emptyAtomicServices,
                    boolean sourceCitationsPresent, int sourceCitationCount) { }

    private final List<Domain> domains;

    SourceAnalysis(SppProject project, List<SppSource> sources) {
        var byDomain = sources.stream().sorted(java.util.Comparator.comparing(SppSource::path))
                .collect(Collectors.groupingBy(SppSource::domain, TreeMap::new, Collectors.toList()));
        domains = byDomain.entrySet().stream().map(entry -> new Domain(project.getDomain(entry.getKey()), entry.getValue(),
                entry.getValue().stream().flatMap(file -> file.tree().compilationUnits().compilationUnit().stream()
                        .map(tree -> new Declaration(file, tree))).toList())).toList();
    }

    List<Domain> domains() { return domains; }

    Progress progress(String stage) {
        int scenarioCount = 0, withFlow = 0, quantumCount = 0, quantumComplete = 0, citations = 0;
        var implemented = new ArrayList<String>();
        var empty = new ArrayList<String>();
        for (var domain : domains) {
            scenarioCount += domain.scenarios().size();
            withFlow += (int) domain.scenarios().stream().filter(d -> hasFlow(d.tree().scenario())).count();
            for (var declaration : domain.atomics()) {
                var atomic = declaration.tree().atomicservice();
                if (atomic.quantumService() != null) {
                    quantumCount++;
                    if (!transfers(atomic).isEmpty()) quantumComplete++;
                }
                var services = implemented(atomic) ? implemented : empty;
                services.add(qualified(domain, atomic.serviceDefinition()));
            }
            citations += domain.citations().size();
        }
        implemented.sort(String::compareTo);
        empty.sort(String::compareTo);
        return new Progress(stage, scenarioCount, withFlow, quantumCount, quantumComplete, implemented.size(),
                List.copyOf(implemented), List.copyOf(empty), citations != 0, citations);
    }

    List<String> incomplete(String stage) {
        var errors = new ArrayList<String>();
        if (domains.stream().allMatch(domain -> domain.scenarios().isEmpty()))
            errors.add("Define at least one Scenario.");
        if (stage.equals("scenarios")) return errors;
        for (var domain : domains) {
            if (!domain.scenarios().isEmpty() && !domain.hasParticipants())
                errors.add("Domain " + domain.model().getName() + " needs a participant declaration (Entity, Role, Contract or Reference).");
            if (!stage.equals("flow")) continue;
            for (var declaration : domain.scenarios()) {
                var scenario = declaration.tree().scenario();
                if (!hasFlow(scenario))
                    errors.add("Scenario " + qualified(domain, scenario.serviceDefinition()) + " has no flow.");
            }
            for (var declaration : domain.atomics()) {
                var atomic = declaration.tree().atomicservice();
                if (atomic.quantumService() != null && transfers(atomic).isEmpty())
                    errors.add("Quantum update " + qualified(domain, atomic.serviceDefinition()) + " has no transfer.");
            }
        }
        return errors;
    }

    private static String qualified(Domain domain, ServiceDefinitionContext definition) {
        return domain.model().getName() + "." + definition.Identifier().getText();
    }

    static boolean hasFlow(ScenarioContext scenario) {
        return Trees.getDescendants(scenario.scenarioDeclaration()).stream().anyMatch(AtomiccallContext.class::isInstance);
    }

    static boolean implemented(AtomicserviceContext atomic) {
        if (atomic.roleProviders() != null) return true;
        if (atomic.calculationBody() == null) return false;
        return Trees.getDescendants(atomic.calculationBody()).stream().anyMatch(node ->
                node instanceof CalculationStatementContext statement && statement.calculationBody() == null
                        && !(statement.getChildCount() == 1 && ";".equals(statement.getText())));
    }

    static List<QuantumTransferContext> transfers(AtomicserviceContext atomic) {
        return atomic.calculationBody() == null ? List.of()
                : Trees.getDescendants(atomic.calculationBody()).stream().filter(QuantumTransferContext.class::isInstance)
                .map(QuantumTransferContext.class::cast).toList();
    }

    static List<ParseTree> children(ParserRuleContext tree) {
        return tree.children == null ? List.of() : tree.children;
    }

    static String text(ParserRuleContext tree) {
        return text(tree, tree.getStop().getStopIndex() + 1);
    }

    static String text(ParserRuleContext tree, int end) {
        var start = tree.getStart();
        return start.getInputStream().getText(Interval.of(start.getStartIndex(), end - 1)).strip();
    }

    static String tag(List<String> documentation, String tag) {
        String prefix = "@" + tag + " ";
        return documentation.stream().filter(line -> line.startsWith(prefix))
                .map(line -> line.substring(prefix.length()).strip()).filter(value -> !value.isEmpty())
                .findFirst().orElse("");
    }
}
