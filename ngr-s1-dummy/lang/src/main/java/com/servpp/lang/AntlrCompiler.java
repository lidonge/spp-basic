package com.servpp.lang;

import com.servpp.lang.general.GeneratorErrorListener;
import com.servpp.lang.general.IAntlrParserExecutor;
import org.antlr.v4.runtime.ANTLRInputStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeWalker;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * @author lidong@date 2023-11-22@version 1.0
 */
public abstract class AntlrCompiler {
    File antlrFile;
    public AntlrCompiler(File antlrFile) {
        this.antlrFile = antlrFile;
    }

    public abstract ParseTreeListener compile() throws IOException;

    private Consumer<ParserRuleContext> parsed;

    public ParseTreeListener compile(Consumer<ParserRuleContext> observer)
            throws IOException {
        parsed = observer;
        try {
            return compile();
        } finally {
            parsed = null;
        }
    }

    protected abstract Parser getParser() throws IOException;

    protected void parseFile(Parser sppParser, IAntlrParserExecutor executor, ParseTreeListener listener)
            throws IOException {
        ParserRuleContext tree = parseTree(sppParser, executor);
        walkTree(listener, tree);
    }

    protected ParserRuleContext parseTree(Parser sppParser, IAntlrParserExecutor executor) throws IOException {
        sppParser.getInterpreter().setPredictionMode(PredictionMode.SLL);
        sppParser.removeErrorListeners();
        var errors = new GeneratorErrorListener(antlrFile);
        sppParser.addErrorListener(errors);

        ParserRuleContext tree;
        try {
            tree = executor.execute(); // STAGE 1
//            System.out.println(tree.toStringTree());
        } catch (RuntimeException ex) {
            throw new IOException("Failed to parse " + antlrFile + ".", ex);
        }
        if (sppParser.getNumberOfSyntaxErrors() > 0) {
            if (errors.ruleDiagnostic() != null) throw new IOException(errors.ruleDiagnostic());
            throw new IOException("Failed to parse " + antlrFile + " with "
                    + sppParser.getNumberOfSyntaxErrors() + " syntax error(s).");
        }
        if (tree == null) {
            throw new IOException("Failed to parse " + antlrFile + ": parser returned no parse tree.");
        }

        return tree;
    }

    protected void walkTree(ParseTreeListener listener, ParserRuleContext tree) {
        createWalker().walk(listener, tree);
        if (parsed != null) parsed.accept(tree);
    }

    protected ParseTreeWalker createWalker() { return new ParseTreeWalker(); }

    protected CharStream getCharStream() throws IOException {
        FileInputStream reader = new FileInputStream(antlrFile);
        byte[] bytes = reader.readAllBytes();
        reader.close();
        String sql = new String(bytes);
        var stream = new ANTLRInputStream(sql);
        stream.name = antlrFile.getPath();
        return stream;
    }
}
