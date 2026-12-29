grammar Spp;

import JavaExpr;

program
    : servicedomain compilationUnits EOF
    ;

servicedomain
    : 'domain' domainname ';'
    ;

domainname
    : Identifier
    ;

// Keywords are contextual. Wherever a business name stands (field, local, member, enum value, key, argument),
// (Identifier | nameKeyword) accepts any keyword as the name; statement and declaration heads and type positions
// keep the bare keywords. Only the literals null, true and false stay reserved. The keyword token is retyped
// to Identifier and lifted into its parent (flattenKeyword in Base.g4), so the rest of the compiler sees a name.
nameKeyword
    @after { flattenKeyword(_localctx); }
    : OtherKeyword
        | 'domain' | 'const' | 'Enum' | 'Entity' | 'Reference' | 'from' | 'business' | 'String' | 'quantum'
    | 'Role' | 'Contract' | 'short' | 'take' | 'as' | 'takeall' | 'mapsame' | 'Scenario' | 'serial'
    | 'parallel' | 'atomic' | 'require' | 'check' | 'if' | 'else' | 'while' | 'for' | 'switch' | 'break'
    | 'continue' | 'case' | 'default' | 'new' | 'query' | 'calculate' | 'update' | 'insert' | 'delete'
    | 'transaction' | 'REQUIRED' | 'REQUIRES_NEW' | 'NESTED' | 'identify' | 'bounds' | 'boolean' | 'char'
    | 'DateTime' | 'int' | 'long' | 'float' | 'double' | 'decimal' | 'BigDecimal' | 'BigInteger'
    ;

compilationUnits
    : (compilationUnit)*
    ;

compilationUnit
    : entity
    | enumeration
    | role
    | actas
    | atomicservice
    | scenario
    | constantDeclaration
    | constantDate
    | prefabDeclaration
    ;

// A prefab function: a pure, hashed calculation function of the business layer, usable only in a transfer amount
// (docs/server-side-amount.md). prefab and return are contextual words, so they stay usable as names. The body
// accepts any statement so that a body of the wrong shape is a stable compile error, not a syntax error.
prefabDeclaration
    : prefabWord prefabResultType Identifier '(' (prefabParameter (',' prefabParameter)*)? ')' prefabBody
    ;

prefabWord : {getCurrentToken().getText().equals("prefab")}? Identifier;

prefabResultType
    : primitiveType numericPrecision?
    ;

prefabParameter
    : primitiveType numericPrecision? Identifier
    ;

prefabBody
    : '{' prefabStatement* '}'
    ;

prefabStatement
    : prefabReturn expression ';'
    | calculationStatement
    ;

prefabReturn : {getCurrentToken().getText().equals("return")}? Identifier;

constantDeclaration
    : 'const' primitiveType Identifier '=' constantSign=('-' | '+')? literal ';'
;

// const Date CUTOFF = Date("2026-12-31"); const DateTime LAUNCH = DateTime("2026-12-10T10:00:00Z");
// the type and constructor words are checked by the handler.
constantDate
    : 'const' typeWord=(Identifier | 'DateTime') name=Identifier '=' callWord=(Identifier | 'DateTime') '(' StringLiteral ')' ';'
    ;
enumeration
    : 'Enum' Identifier enumValueFields? '{' enumBody '}'
    ;

// Enum members that carry values: Enum Period(int months, int days) { MONTHLY(1, 0), WEEKLY(0, 7) }.
// period.months is then that member's value (compile-time table, no runtime lookup).
enumValueFields
    : '(' enumValueField (',' enumValueField)* ')'
    ;

enumValueField
    : primitiveType numericPrecision? (Identifier | nameKeyword)
    ;

enumValues
    : '(' enumValue (',' enumValue)* ')'
    ;

enumValue
    : constantSign=('-' | '+')? literal
    ;

enumBody
    : enumBodyIdentifier (',' enumBodyIdentifier)*
    ;

enumBodyIdentifier
    : (Identifier | nameKeyword) enumValues? (':' (StringLiteral (',' StringLiteral)* (':' enumFallback)? | enumFallback))?
    ;

enumFallback
    : OtherKeyword
    | NullLiteral
    ;

entity
    : ('Entity' | 'Reference' ) Identifier shortNames? ('from' qualifiedName)? entityBody
    ;

entityBody
    :   '{' entityBodyDeclaration* retirement? '}'
    ;

entityBodyDeclaration
    : {!("retire".equals(getCurrentToken().getText()) && "when".equals(_input.LT(2).getText()))}? fieldDeclaration
    ;

fieldDeclaration
    : ('business' '(' StringLiteral ')')?
      (type nullable='?'? variableDeclaratorId | 'String' '(' IntegerLiteral ')' (Identifier | nameKeyword) | entitytype variableDeclaratorId?) arrayModifiers? ';'
    ;

arrayModifiers
    : sppOrdered pickBy orderKey=Identifier uniqueModifier?
    | uniqueModifier
    ;

sppOrdered : {"ordered".equals(getCurrentToken().getText())}? Identifier;

variableDeclaratorId
    :   (Identifier | nameKeyword) ('[' ']')*
    ;

type
    :   primitiveType numericPrecision? ('[' ']')*
    |   quantumNumber
    ;

quantumNumber
    :   'quantum' numberType numericPrecision?
    ;

role
    : 'Role' Identifier shortNames? (roleBody | ';')
    | 'Contract' Identifier shortNames? roleBody
    ;

shortNames
    : 'short' Identifier (',' Identifier)?
    ;

roleBody
    : entityBody
    ;

retirement
    : {"retire".equals(getCurrentToken().getText())}? Identifier
      {"when".equals(getCurrentToken().getText())}? Identifier expression ';'
    ;

actas
    : 'take' Identifier (',' Identifier)* 'as' Identifier (mapBody | ';')
    ;

mapBody
    : '{' mapDeclaration* '}'
    ;

mapDeclaration
    : mapfield
    | mapExpression
    | fieldDeclaration
    | takeall ';'
    | mapsame ';'
    ;

mapfield
    : (primitiveType | entitytype) (Identifier | nameKeyword) '=' (Identifier | nameKeyword) ';'
    ;

mapExpression
    : (Identifier | nameKeyword) '=' expression ';'
    ;

takeall
    : 'takeall'
    ;

mapsame
    : 'mapsame'
    ;

scenario
    : readonlyModifier? 'Scenario' autosort? serviceDefinition '{' scenarioDeclaration '}'
    | readonlyModifier? 'Scenario' autosort? scenarioAlias
    ;

// Scenario s = calc; is the scenario that only calls the calculate calc of its domain with the calculate's parameters.
scenarioAlias
    : Identifier '=' Identifier ';'
    ;

readonlyModifier
    : {getCurrentToken().getText().equals("readonly")}? Identifier
    ;

autosort
    : 'serial'
    | 'parallel'
    ;

atomicservice
    : (quantumService 'atomic'? | 'atomic') servicetype serviceDefinition (';' | calculationBody | roleProviders ';')
    ;

roleProviders
    : {getCurrentToken().getText().equals("by")}? Identifier roleProvider (',' roleProvider)*
    ;

roleProvider
    : {getCurrentToken().getText().equals("self")}? Identifier '(' Identifier (',' Identifier)* ')'
    | Identifier
    ;

calculationBody
    : '{' calculationStatement* '}'
    ;

calculationStatement
    : calculationBody
    | quantumTransfer ';'
    | calculationAssignment ';'
    | calculationLocal ';'
    | 'require' '(' expression ',' rejectionCode ')' ';'
    | 'check' '(' expression ')' ';'
    | atomiccall
    | 'if' '(' expression ')' calculationStatement ('else' calculationStatement)?
    | 'while' '(' expression ')' calculationStatement
    | 'for' '(' calculationLocal ':' expression ')' calculationStatement
    | 'for' '(' (calculationLocal | calculationUpdates)? ';' expression? ';' calculationUpdates? ')' calculationStatement
    | 'switch' '(' expression ')' '{' calculationCase* '}'
    | ('break' | 'continue') ';'
    | ';'
    ;

quantumTransfer
    : qualifiedName '->' qualifiedName ':' expression
    ;

rejectionCode
    : expression
    ;

// the word by in: ordered by key
pickBy : {getCurrentToken().getText().equals("by")}? Identifier;

calculationCase
    : ('case' expression | 'default') ':' calculationStatement*
    ;

calculationLocal
    : (primitiveType numericPrecision? | Identifier) ('[' ']')? (Identifier | nameKeyword) ('=' expression)? (',' (Identifier | nameKeyword) ('=' expression)?)*
    ;

calculationUpdates
    : calculationAssignment (',' calculationAssignment)*
    ;

calculationAssignment
    : qualifiedName '+=' objectLiteral
    | qualifiedName ('=' | '+=' | '-=' | '*=' | '/=' | '%=') expression
    | qualifiedName ('++' | '--')
    | ('++' | '--') qualifiedName
    ;

primaryExpr
    : primaryExprLiteral
    | primaryExprQualified
    | calculationFunction
    | participantConstruction
    ;

participantConstruction
    : 'new' Identifier ('(' ')' | '[' ']' '{' (expression (',' expression)*)? '}')
    ;

// xs += {amount: fee}; appends a new element with the listed fields set; the other fields keep their defaults.
objectLiteral
    : '{' (objectField (',' objectField)*)? '}'
    ;

objectField
    : (Identifier | nameKeyword) ':' expression
    ;

// DateTime("2026-12-10T10:00:00Z") and DateTime(d): the type keyword also names its constructor.
calculationFunction
    : (Identifier | 'DateTime') '(' expression (',' expression)* ')'
    ;

quantumService
    : 'quantum'
    ;

serviceDefinition
    : Identifier '(' parameterDeclarations? ')'
    ;

servicetype
    : 'query'
    | 'check'
    | 'calculate'
    | 'update'
    | 'insert'
    | 'delete'
    ;

entitytype
    : Identifier  ('[' ']')*
    ;

parameterDeclarations
    : parameterDeclaration (',' parameterDeclaration)*
    ;

parameterDeclaration
    locals [String bindingName, String wireName]
    : queryKey roletype (Identifier | nameKeyword)?
    | type (Identifier | nameKeyword)?
    | roletype (Identifier | nameKeyword)
    | roletype
    ;

queryKey : {getCurrentToken().getText().equals("key")}? Identifier;

roletype
    : Identifier ('[' ']')*
    ;
scenarioDeclaration
    : executegroup
    ;
executegroup
    : (atomiccall | serialgroup | parallelgroup | scenarioIf | transactionStatements | scenarioLoop)*
    ;
serialgroup
    : 'serial' '{' (atomiccall | serialgroup | parallelgroup | scenarioIf | transactionStatements | scenarioLoop)* '}'
    ;
parallelgroup
    : 'parallel' '{' (atomiccall | serialgroup | parallelgroup | scenarioIf | transactionStatements | scenarioLoop)* '}'
    ;

scenarioIf
    : 'if' '(' expression ')' scenarioBranch ('else' (scenarioBranch | scenarioIf))?
    ;

scenarioBranch
    : '{' (atomiccall | serialgroup | parallelgroup | transactionStatements | scenarioIf | scenarioLoop)* '}'
    ;

// A bounded, sequential orchestration loop of a scenario: for (slot : slots, max 20) { ... }. The rule accepts
// more than is legal (a typed variable, a missing bound, any header expression, any scenario statement in the body) so
// that each illegal form is a stable SPP_SCENARIO_LOOP_* compile error, not a syntax error (ScenarioLoopRules).
scenarioLoop
    : 'for' '(' (loopType=Identifier ('[' ']')*)? loopVariable ':' expression (',' loopMax loopBound)? ')'
      '{' (atomiccall | serialgroup | parallelgroup | scenarioIf | transactionStatements | scenarioLoop)* '}'
    ;

loopVariable : Identifier | nameKeyword ;

// the word max in: for (slot : slots, max 20)
loopMax : {getCurrentToken().getText().equals("max")}? Identifier ;

loopBound : '-'? IntegerLiteral | Identifier ;

transactionStatements
    : 'transaction' transactionPropagation? '{' (atomiccall | serialgroup | transactionStatements | scenarioIf | scenarioLoop)* '}' transactionFailure?
    ;

transactionFailure
    : {getCurrentToken().getText().equals("fail")}? Identifier ('(' qualifiedName ')')? '{' (atomiccall | serialgroup | parallelgroup | transactionStatements | scenarioIf | scenarioLoop)* '}'
    ;

transactionPropagation
    : 'REQUIRED'
    | 'REQUIRES_NEW'
    | 'NESTED'
    ;

atomiccall
    : uniqueModifier? Identifier ('(' parameters ')')? (readBinding ('else' rejection=qualifiedName)?)? (',' transactionBreak)? quantumBounds? (';' | scenarioBranch ';')
    | 'identify' '(' qualifiedName ')' (',' transactionBreak)? (';' | scenarioBranch ';')
    ;

transactionBreak
    : {getCurrentToken().getText().equals("breakTransaction")}? Identifier
    ;

uniqueModifier : {getCurrentToken().getText().equals("unique")}? Identifier;

readBinding
    : {getCurrentToken().getText().equals("by")}? Identifier readKey (',' readKey)*
    ;

readKey
    : (Identifier | nameKeyword)
    | qualifiedName '=' readConstant
    ;

readConstant
    : (Identifier | nameKeyword)
    | '-'? (IntegerLiteral | FloatingPointLiteral)
    | StringLiteral
    | CharacterLiteral
    | BooleanLiteral
    | NullLiteral
    ;

quantumBounds
    : 'bounds' '{' quantumBound+ '}'
    ;
quantumBound
    : qualifiedName ':' '[' expression ',' expression ']' ';'
    ;

parameters
    :
    | parameter (',' parameter)*
    ;

parameter
    : qualifiedName
    ;

numericPrecision : '(' IntegerLiteral ',' IntegerLiteral (',' Identifier)? ')';
