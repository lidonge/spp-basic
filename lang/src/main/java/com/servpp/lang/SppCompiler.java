package com.servpp.lang;

import com.servpp.lang.general.IConstance.CompilationUnitType;
import com.servpp.lang.general.SppGeneralHandler;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.antlr.SppLexer;
import com.servpp.lang.antlr.SppParser;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.tree.ParseTreeListener;

import java.io.*;

/**
 * @author lidong@date 2023-11-22@version 1.0
 */
public class SppCompiler extends AntlrCompiler {
    SppProject sppProject;
    private CommonTokenStream sourceTokens;

    public java.util.List<String> documentationLines(org.antlr.v4.runtime.Token token) {
        return SppGeneralHandler.documentationLines(sourceTokens, token);
    }
    public SppCompiler(File sppFile,
                       SppProject sppProject) {
        super(sppFile);
        this.sppProject = sppProject;
    }

    @Override
    protected CharStream getCharStream() throws IOException {
        return org.antlr.v4.runtime.CharStreams.fromPath(antlrFile.toPath());
    }

    @Override
    protected Parser getParser() throws IOException {
        CharStream stream = getCharStream();
        SppLexer lexer = new SppLexer(stream);
        var lexicalErrors = new StringBuilder();
        lexer.removeErrorListeners();
        lexer.addErrorListener(new BaseErrorListener() {
            @Override public void syntaxError(Recognizer<?, ?> recognizer, Object symbol, int line,
                                              int column, String message, RecognitionException failure) {
                com.servpp.lang.lint.CompilerDiagnostics.error("SPP_SYNTAX_ERROR", antlrFile, line, column + 1,
                        message, "Replace or remove the unrecognized input.");
                lexicalErrors.append(System.lineSeparator()).append(antlrFile).append(':').append(line)
                        .append(':').append(column + 1).append(' ').append(message);
            }
        });
        var tokens = new CommonTokenStream(lexer);
        tokens.fill();
        if (lexicalErrors.length() != 0) {
            throw new IOException("SPP lexical error(s):" + lexicalErrors);
        }
        sourceTokens = tokens;
        return new SppParser(tokens);
    }
    public SppParser.ProgramContext parse() throws IOException {
        var parser = (SppParser) getParser();
        var tree = (SppParser.ProgramContext) parseTree(parser, parser::program);
        rejectLegacySpelling();
        return tree;
    }

    private void rejectLegacySpelling() throws IOException {
        var found = com.servpp.lang.lint.LegacySpelling.check(java.nio.file.Files.readString(antlrFile.toPath()));
        if (found.isEmpty()) return;
        var message = new StringBuilder("SPP legacy syntax:");
        for (var f : found) {
            com.servpp.lang.lint.CompilerDiagnostics.error("SPP_LEGACY_SYNTAX", antlrFile, f.line(), f.column(), f.message(), f.hint());
            message.append(System.lineSeparator()).append(antlrFile).append(":").append(f.line()).append(":")
                    .append(f.column()).append(" ").append(f.message());
        }
        throw new IOException(message.toString());
    }

    private boolean enumsDeclared;

    /**
     * Declares participant types and enums (with their members) of this source before any source is compiled, so
     * expressions such as Status.DONE resolve whatever the order of the staged files.
     */
    public void declareParticipantTypes(SppParser.ProgramContext tree) {
        var domain = sppProject.addDomain(ParticipantNames.domain(tree));
        var enumHandler = new SppGeneralHandler(sppProject);
        enumHandler.setSppFile(antlrFile);
        enumHandler.setSppDomain(domain);
        for (var unit : tree.compilationUnits().compilationUnit())
            if (unit.enumeration() != null) createWalker().walk(enumHandler, unit.enumeration());
        enumsDeclared = true;
        for (var unit : tree.compilationUnits().compilationUnit()) {
            var atomic = unit.atomicservice();
            if (atomic != null && atomic.quantumService() == null && atomic.servicetype().getText().equals("calculate")) {
                var parameters = atomic.serviceDefinition().parameterDeclarations();
                domain.declareCalculateParameters(atomic.serviceDefinition().Identifier().getText(), parameters == null ? ""
                        : parameters.start.getInputStream().getText(org.antlr.v4.runtime.misc.Interval.of(
                                parameters.start.getStartIndex(), parameters.stop.getStopIndex())));
            }
        }
        for (var unit : tree.compilationUnits().compilationUnit()) {
            if (unit.entity() != null) {
                var entity = unit.entity();
                var kind = "Reference".equals(entity.getStart().getText())
                        ? CompilationUnitType.reference
                        : CompilationUnitType.entity;
                var type = domain.getSppClass(kind, entity.Identifier().getText());
                if (!type.isReal()) type.setType(kind);
            } else if (unit.role() != null) {
                var role = unit.role();
                var kind = "Contract".equals(role.getStart().getText())
                        ? CompilationUnitType.contract
                        : CompilationUnitType.role;
                var type = domain.getSppClass(kind, role.Identifier().getText());
                if (!type.isReal()) type.setType(kind);
            }
        }
    }

    public SppGeneralHandler compile(SppParser.ProgramContext tree, ParticipantNames names) {
        var listener = new SppGeneralHandler(sppProject);
        listener.setSppFile(antlrFile);
        listener.setEnumsDeclared(enumsDeclared);
        listener.setSourceTokens(sourceTokens);
        sppProject.addDomain(ParticipantNames.domain(tree)).setParticipantNames(names);
        expandScenarioAliases(tree);
        names.bind(tree);
        var domain = sppProject.addDomain(ParticipantNames.domain(tree));
        for (var use : names.typeSpellings()) {
            String message = "Participant " + use.spelling() + ": write its short name " + use.shortName() + " (type names are no longer a spelling of a participant).";
            com.servpp.lang.lint.CompilerDiagnostics.error("SPP_LEGACY_SYNTAX", antlrFile, use.token().getLine(),
                    use.token().getCharPositionInLine() + 1, message, "Use the short name " + use.shortName() + ".");
            domain.addAppParseError(antlrFile + ":" + use.token().getLine() + ":" + (use.token().getCharPositionInLine() + 1)
                    + " [SPP_LEGACY_SYNTAX] " + message);
        }
        walkTree(listener, tree);
        return listener;
    }

    /**
     * Scenario s = calc; is replaced, before anything reads the tree, by the scenario it abbreviates: the parameters of the
     * calculate calc of this domain and a body that calls calc. Everything after this point sees the explicit wrapper.
     */
    private void expandScenarioAliases(SppParser.ProgramContext tree) {
        var domain = sppProject.addDomain(ParticipantNames.domain(tree));
        for (var unit : tree.compilationUnits().compilationUnit()) {
            var scenario = unit.scenario();
            if (scenario == null || scenario.scenarioAlias() == null) continue;
            var alias = scenario.scenarioAlias();
            String name = alias.Identifier(0).getText(), target = alias.Identifier(1).getText();
            String parameters = domain.calculateParameters(target);
            if (parameters == null) {
                domain.addAppParseError("Scenario " + name + " = " + target + ": " + target + " is not a calculate of domain "
                        + domain.getName() + ". An alias names a calculate declared in the same domain. At line "
                        + alias.getStart().getLine() + ". [SCENARIO_ALIAS_TARGET]");
                parameters = "";
            }
            var text = new StringBuilder();
            if (scenario.readonlyModifier() != null) text.append(scenario.readonlyModifier().getText()).append(' ');
            text.append("Scenario ");
            if (scenario.autosort() != null) text.append(scenario.autosort().getText()).append(' ');
            text.append(name).append('(').append(parameters).append(") { ").append(target).append("; }");
            var lexer = new SppLexer(org.antlr.v4.runtime.CharStreams.fromString(text.toString(), antlrFile.toString()));
            lexer.removeErrorListeners();
            var tokens = new CommonTokenStream(lexer);
            tokens.fill();
            for (var token : tokens.getTokens()) {
                if (token instanceof org.antlr.v4.runtime.CommonToken common) {
                    common.setLine(alias.getStart().getLine());
                    common.setCharPositionInLine(alias.getStart().getCharPositionInLine());
                }
            }
            var parser = new SppParser(tokens);
            var expanded = parser.scenario();
            expanded.start = scenario.start;
            int at = unit.children.indexOf(scenario);
            unit.children.set(at, expanded);
            expanded.setParent(unit);
        }
    }

    @Override
    public ParseTreeListener compile() throws IOException {
        var tree = parse();
        var names = new ParticipantNames();
        names.add(tree);
        declareParticipantTypes(tree);
        return compile(tree, names);
    }
}
