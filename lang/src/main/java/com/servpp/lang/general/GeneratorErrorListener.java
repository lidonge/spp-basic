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
                && "while".equals(token.getText())
                && parser.getRuleInvocationStack().contains("scenario")) {
            ruleDiagnostic = file + ":" + line + ":" + (charPositionInLine + 1)
                    + " [data-access] A scenario cannot use while. A bounded orchestration loop is for (slot : slots, max N) { ... };"
                    + " otherwise read the set with an array query and loop in a calculate.";
            msg = ruleDiagnostic;
        }
        if (ruleDiagnostic == null && recognizer instanceof com.servpp.lang.antlr.AppParser parser
                && offendingSymbol instanceof org.antlr.v4.runtime.Token token) {
            var retired = retiredPushdown(parser.getInputStream(), token.getTokenIndex());
            if (retired != null) {
                ruleDiagnostic = file + ":" + retired.first().getLine() + ":" + (retired.first().getCharPositionInLine() + 1)
                        + " APP `pushdown " + retired.service() + " to " + retired.pool() + ";` is no longer supported:"
                        + " the form was removed together with QService hosted calculate."
                        + " To run service `" + retired.service() + "` in QService, list it in an APP"
                        + " `push group <Name> services " + retired.service() + ";` (hosted push);"
                        + " a service that is in no push group runs locally.";
                msg = ruleDiagnostic;
            }
        }
        com.servpp.lang.lint.CompilerDiagnostics.error("SPP_SYNTAX_ERROR", file, line, charPositionInLine + 1,
                msg, "Correct the syntax at the reported token.");
        getLogger().error("{}:{}:{} {}",file , line , (charPositionInLine + 1), msg);
    }

    private record RetiredPushdown(org.antlr.v4.runtime.Token first, String service, String pool) { }

    /**
     * The retired APP statement {@code pushdown <service> to <pool>;} that holds the token at {@code index}, or null for any
     * other statement. It is recognised by its first three tokens (pushdown, an identifier, to), so a missing {@code ;}
     * neither hides it nor pulls in the next statement.
     */
    private static RetiredPushdown retiredPushdown(org.antlr.v4.runtime.TokenStream tokens, int index) {
        if (tokens instanceof org.antlr.v4.runtime.BufferedTokenStream buffered) buffered.fill();
        int size = tokens.size();
        if (size == 0) return null;
        int start = -1;
        for (int i = Math.min(index, size - 1); i >= 0; i--) {
            var token = tokens.get(i);
            if (token.getChannel() != org.antlr.v4.runtime.Token.DEFAULT_CHANNEL) continue;
            if (i < index && (";".equals(token.getText()) || "}".equals(token.getText()))) break;
            start = i;
        }
        if (start < 0 || !"pushdown".equals(tokens.get(start).getText())) return null;
        var following = new java.util.ArrayList<org.antlr.v4.runtime.Token>();
        for (int i = start + 1; i < size && following.size() < 3; i++) {
            var token = tokens.get(i);
            if (token.getChannel() == org.antlr.v4.runtime.Token.DEFAULT_CHANNEL) following.add(token);
        }
        if (following.size() < 2 || following.get(0).getType() != com.servpp.lang.antlr.AppParser.Identifier
                || !"to".equals(following.get(1).getText())) return null;
        String pool = following.size() == 3 && following.get(2).getType() == com.servpp.lang.antlr.AppParser.Identifier
                ? following.get(2).getText() : "<pool>";
        return new RetiredPushdown(tokens.get(start), following.get(0).getText(), pool);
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
