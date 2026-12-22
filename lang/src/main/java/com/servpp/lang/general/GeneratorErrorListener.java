package com.servpp.lang.general;

import com.servpp.ILogable;
import org.antlr.v4.runtime.ANTLRErrorListener;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.dfa.DFA;

import java.io.File;
import java.util.BitSet;

/**
 * @author lidong@date 2023-11-01@version 1.0
 */
public class GeneratorErrorListener implements ANTLRErrorListener, ILogable {
    File file;
    private String ruleDiagnostic;
    public String ruleDiagnostic() { return ruleDiagnostic; }
    public GeneratorErrorListener(File file) {
        this.file = file;
    }

    @Override
    public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine, String msg, RecognitionException e) {
        if (recognizer instanceof com.servpp.lang.antlr.SppParser parser
                && offendingSymbol instanceof org.antlr.v4.runtime.Token token
                && java.util.Set.of("while", "for").contains(token.getText())
                && parser.getRuleInvocationStack().contains("scenario")) {
            ruleDiagnostic = file + ":" + line + ":" + (charPositionInLine + 1)
                    + " [data-access] A scenario cannot loop. Read the set with an array query in the scenario and loop in a calculate.";
            msg = ruleDiagnostic;
        }
        if (ruleDiagnostic == null && recognizer instanceof com.servpp.lang.antlr.AppParser parser
                && offendingSymbol instanceof org.antlr.v4.runtime.Token token) {
            var retired = retiredPushdown(parser.getInputStream(), token.getTokenIndex());
            if (retired != null) {
                ruleDiagnostic = file + ":" + retired.getLine() + ":" + (retired.getCharPositionInLine() + 1)
                        + " APP `" + statementText(retired) + "` was removed together with"
                        + " QService hosted calculate. To run these services in QService, list them in an APP"
                        + " `push group <Name> services <service>, ...;` (hosted push); without it they run locally.";
                msg = ruleDiagnostic;
            }
        }
        com.servpp.lang.lint.CompilerDiagnostics.error("SPP_SYNTAX_ERROR", file, line, charPositionInLine + 1,
                msg, "Correct the syntax at the reported token.");
        getLogger().error("{}:{}:{} {}",file , line , (charPositionInLine + 1), msg);
    }

    /** The {@code pushdown} token that opens the APP statement holding {@code index}, or null for any other statement. */
    private static org.antlr.v4.runtime.Token retiredPushdown(org.antlr.v4.runtime.TokenStream tokens, int index) {
        org.antlr.v4.runtime.Token first = null;
        for (int i = Math.min(index, tokens.size() - 1); i >= 0; i--) {
            var token = tokens.get(i);
            if (token.getChannel() != org.antlr.v4.runtime.Token.DEFAULT_CHANNEL) continue;
            if (i < index && (";".equals(token.getText()) || "}".equals(token.getText()))) break;
            first = token;
        }
        return first != null && "pushdown".equals(first.getText()) ? first : null;
    }

    /** The source text of the statement that starts at {@code start}, through its {@code ;}, whitespace collapsed. */
    private static String statementText(org.antlr.v4.runtime.Token start) {
        var chars = start.getInputStream();
        int end = Math.min(chars.size() - 1, start.getStartIndex() + 400);
        String text = chars.getText(org.antlr.v4.runtime.misc.Interval.of(start.getStartIndex(), end));
        int semicolon = text.indexOf(';');
        if (semicolon >= 0) text = text.substring(0, semicolon + 1);
        return text.replaceAll("\\s+", " ").trim();
    }

    @Override
    public void reportAmbiguity(Parser recognizer, DFA dfa, int startIndex, int stopIndex, boolean exact, BitSet ambigAlts, ATNConfigSet configs) {
        getLogger().error("reportAmbiguity {}:{} {}", startIndex, stopIndex , exact);
    }

    @Override
    public void reportAttemptingFullContext(Parser recognizer, DFA dfa, int startIndex, int stopIndex, BitSet conflictingAlts, ATNConfigSet configs) {
        getLogger().error("reportAttemptingFullContext {}:{}",startIndex , stopIndex );
    }

    @Override
    public void reportContextSensitivity(Parser recognizer, DFA dfa, int startIndex, int stopIndex, int prediction, ATNConfigSet configs) {
        getLogger().error("reportContextSensitivity {}:{} {}",startIndex, stopIndex,prediction);
    }
}
