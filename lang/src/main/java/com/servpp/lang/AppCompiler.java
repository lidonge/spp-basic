package com.servpp.lang;

import com.servpp.lang.general.app.AppGeneralHandler;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.antlr.*;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.tree.ParseTreeListener;

import java.io.File;
import java.io.IOException;

/**
 * @author lidong@date 2023-11-21@version 1.0
 */
public class AppCompiler extends AntlrCompiler{
    SppProject sppProject;
    public AppCompiler(File antlrFile, SppProject sppProject) {
        super(antlrFile);
        this.sppProject = sppProject;
    }

    @Override
    protected Parser getParser() throws IOException {
        CharStream stream = getCharStream();
        AppLexer lexer1 = new AppLexer(stream);
        CommonTokenStream tokens1 = new CommonTokenStream(lexer1);
        AppParser parser1 = new AppParser(tokens1);
        return parser1;
    }

    /**
     * Which rule blocks a walk visits. A domain's APP files are walked in two passes over all files, so that table
     * declarations of every file are known before any scope, play or mapping that names them is resolved.
     */
    public enum Pass { ALL, TABLES, REST }
    private Pass pass = Pass.ALL;

    private static boolean declaresTables(AppParser.RuleBlockContext block) {
        return block.annotatableRule() != null && block.annotatableRule().tables() != null;
    }

    private void rejectLegacySpelling() throws IOException {
        var found = com.servpp.lang.lint.LegacySpelling.checkApp(java.nio.file.Files.readString(antlrFile.toPath()));
        if (found.isEmpty()) return;
        var message = new StringBuilder("APP legacy syntax:");
        for (var f : found) {
            com.servpp.lang.lint.CompilerDiagnostics.error("SPP_LEGACY_SYNTAX", antlrFile, f.line(), f.column(), f.message(), f.hint());
            message.append(System.lineSeparator()).append(antlrFile).append(":").append(f.line()).append(":")
                    .append(f.column()).append(" ").append(f.message());
        }
        throw new IOException(message.toString());
    }

    public AppParser.ProgramContext parse() throws IOException {
        rejectLegacySpelling();
        var parser = (AppParser) getParser();
        return (AppParser.ProgramContext) parseTree(parser, parser::program);
    }

    public AppGeneralHandler newHandler() { return new AppGeneralHandler(antlrFile, sppProject); }

    public void walk(AppGeneralHandler listener, AppParser.ProgramContext tree, Pass selected) {
        pass = selected;
        try { createWalker().walk(listener, tree); } finally { pass = Pass.ALL; }
    }

    @Override protected org.antlr.v4.runtime.tree.ParseTreeWalker createWalker() {
        return new org.antlr.v4.runtime.tree.ParseTreeWalker() {
            @Override public void walk(ParseTreeListener listener, org.antlr.v4.runtime.tree.ParseTree tree) {
                if (tree instanceof AppParser.RuleBlockContext block && pass != Pass.ALL
                        && declaresTables(block) != (pass == Pass.TABLES)) return;
                if (tree instanceof AppParser.PhySharedEnvironmentContext shared) {
                    // Only inherited, never applied in place; a second declaration of a name is reported here.
                    if (listener instanceof AppGeneralHandler handler)
                        PhyInheritance.checkDeclaration(sppProject, antlrFile.getName(), shared, message -> handler.logSppError(shared, message));
                    return;
                }
                if (tree instanceof AppParser.PhyEnvironmentContext environment) {
                    if (!environment.Identifier().getText().equals(System.getProperty("spp.environment", "develop"))) return;
                    if (environment.phyInherits() != null) { walkInherited(listener, environment); return; }
                }
                super.walk(listener, tree);
            }
        };
    }

    /** An inheriting environment applies the effective items of its parents and itself, in the documented order. */
    private void walkInherited(ParseTreeListener listener, AppParser.PhyEnvironmentContext environment) {
        var handler = listener instanceof AppGeneralHandler general ? general : null;
        var items = PhyInheritance.effectiveItems(sppProject, environment,
                message -> { if (handler != null) handler.logSppError(environment, message); });
        listener.enterEveryRule(environment);
        environment.enterRule(listener);
        for (var unit : items) {
            if (unit.subs() == null) { createWalker().walk(listener, unit.item()); continue; }
            // a block assembled from the inherited and the declared inner items
            var item = unit.item();
            var block = unit.block();
            listener.enterEveryRule(item); item.enterRule(listener);
            listener.enterEveryRule(block); block.enterRule(listener);
            for (var header : unit.header()) createWalker().walk(listener, header);
            for (var inner : unit.subs()) createWalker().walk(listener, inner);
            block.exitRule(listener); listener.exitEveryRule(block);
            item.exitRule(listener); listener.exitEveryRule(item);
        }
        environment.exitRule(listener);
        listener.exitEveryRule(environment);
    }

    /** Makes the shared PHY environments of this file visible to inheriting environments of any file. */
    public void registerSharedEnvironments(AppParser.ProgramContext tree) {
        PhyInheritance.register(sppProject, antlrFile.getName(), tree);
    }

    @Override
    public ParseTreeListener compile() throws IOException {
        rejectLegacySpelling();
        AppParser appParser = (AppParser) getParser();
        AppGeneralHandler listener = new AppGeneralHandler(antlrFile, sppProject);

        parseFile(appParser, () -> {
            var tree = appParser.program();
            if (tree != null) registerSharedEnvironments(tree);
            return tree;
        }, listener);
        return listener;
    }
}
