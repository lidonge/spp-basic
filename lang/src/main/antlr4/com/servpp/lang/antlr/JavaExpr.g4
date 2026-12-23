grammar JavaExpr;

import Base;

@parser::members {
    // A keyword in a name position: retype the token to Identifier and replace its rule node by the bare token,
        // so the parse tree is the same as for an ordinary name.
        private void flattenKeyword(ParserRuleContext keyword) {
            if (!(keyword.getParent() instanceof ParserRuleContext parent) || parent.children == null
                    || keyword.getChildCount() != 1 || !(keyword.getChild(0) instanceof org.antlr.v4.runtime.tree.TerminalNode name)
                    || !(name.getSymbol() instanceof WritableToken token)) return;
            int at = parent.children.lastIndexOf(keyword);
            if (at < 0) return;
            token.setType(Identifier);
            var lifted = new org.antlr.v4.runtime.tree.TerminalNodeImpl(token);
            lifted.setParent(parent);
            parent.children.set(at, lifted);
        }

    private boolean businessMath() { return getRuleIndex("calculationFunction") >= 0; }

    private void checkAbsoluteBar(Token bar) {
        if (bar.getText().equals("||")) {
            notifyErrorListeners(bar, "Adjacent absolute-value bars form logical OR. Separate the bars with spaces or use .abs.", null);
        }
    }
}

expression
    :   textReceiver '<' (textIndex | textIndex? ':' textIndex?) '>' # substringExpr
    |   primaryExpr # primExpr
    |   '(' expression ')' # parenthesesExpr
    |   {businessMath()}? open=('|' | '||') {checkAbsoluteBar($open);}
        expression close=('|' | '||') {checkAbsoluteBar($close);} # absoluteExpr
    |   '[' expression ',' expression ']' # rangeExpr
    |   expression '[' expression ']' # arrayExpr
    |   expression {businessMath()}? '.' (Identifier | nameKeyword) '(' expression (',' expression)* ')' # numericPropertyCallExpr
    |   expression '.' (Identifier | nameKeyword) # memberExpr
    |   expression ('++' | '--') # rightIncDecExpr
    |   expression {java.util.Set.of("day", "days", "month", "months", "year", "years", "hour", "hours", "minute", "minutes", "second", "seconds").contains(getCurrentToken().getText())}? Identifier # quantityExpr
    |   <assoc=right> expression {businessMath()}? '^' expression # powerExpr
    |   ('+'|'-'|'++'|'--') expression # leftIncDecAndSignExpr
    |   '#' expression # textNumberExpr
    |   ('~'|'!') expression # bitAndLogicNotExpr
    |   expression ('*'|'/'|'%') expression # devMultModeExpr
    |   expression ('+'|'-') expression # plusMinusExpr
    |   expression ('<' '<' | '>' '>' '>' | '>' '>') expression # shiftExpr
    |   expression ('<=' | '>=' | '>' | '<') expression # logicGreatLessExpr
    |   expression {"in".equals(getCurrentToken().getText())}? Identifier setLiteral # inSetExpr
    |   expression {"not".equals(getCurrentToken().getText())}? Identifier {"in".equals(getCurrentToken().getText())}? Identifier setLiteral # notInSetExpr
    |   expression {"in".equals(getCurrentToken().getText())}? Identifier expression # inExpr
    |   expression {"not".equals(getCurrentToken().getText())}? Identifier {"in".equals(getCurrentToken().getText())}? Identifier expression # notInExpr
    |   expression ('==' | '!=' | '~=') expression # logicEqualsExpr
    |   expression '&' expression # bitAndExpr
    |   expression {!businessMath()}? '^' expression # bitXorExpr
    |   expression {!businessMath()}? '|' expression # bitOrExpr
    |   expression '&&' expression # logicAndExpr
    |   expression '||' expression # logicOrExpr
    |   <assoc=right> expression '?' expression ':' expression # questionExpr
    |   <assoc=right> expression
        (   '='
        |   '+='
        |   '-='
        |   '*='
        |   '/='
        |   '&='
        |   {!businessMath()}? '|='
        |   {!businessMath()}? '^='
        |   '>>='
        |   '>>>='
        |   '<<='
        |   '%='
        )
        expression # assignExpr
    ;

// A constant set after in / not in: x in {A, B, C}. Elements are checked to be constants of x's type.
setLiteral
    :   '{' expression (',' expression)* '}'
    ;

// A substring follows a primary: s<i>, s<i:j>, s<i:>, s<:j>. It is listed before primExpr so that, where both
// readings parse (s<i> + t), the substring wins; the other reading would order a boolean, which SPP rejects.
textReceiver
    :   primaryExpr
    |   '(' expression ')'
    ;

// Bounds of a substring s<i>, s<i:j>, s<i:>, s<:j>: additive arithmetic only. Anything else goes in parentheses,
// so a<b && c>-1 stays two comparisons: every other reading orders a boolean, which SPP rejects.
textIndex
    :   '(' expression ')'
    |   primaryExpr
    |   <assoc=right> textIndex {businessMath()}? '^' textIndex
    |   ('+'|'-') textIndex
    |   '#' textIndex
    |   textIndex ('*'|'/'|'%') textIndex
    |   textIndex ('+'|'-') textIndex
    ;

primaryExpr
    :   primaryExprLiteral
    |   primaryExprQualified
    ;

primaryExprQualified
    : qualifiedName
    ;


primaryExprLiteral
    : literal
    ;

literal
    :   IntegerLiteral
    |   FloatingPointLiteral
    |   CharacterLiteral
    |   StringLiteral
    |   BooleanLiteral
    |   NullLiteral
    ;
