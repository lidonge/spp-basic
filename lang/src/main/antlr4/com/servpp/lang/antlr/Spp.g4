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
enumeration
    : 'Enum' Identifier '{' enumBody '}'
    ;

enumBody
    : enumBodyIdentifier (',' enumBodyIdentifier)*
    ;

enumBodyIdentifier
    : Identifier (':' (StringLiteral (',' StringLiteral)* (':' enumFallback)? | enumFallback))?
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
      (type variableDeclaratorId | 'String' '(' IntegerLiteral ')' Identifier | entitytype variableDeclaratorId?) arrayModifiers? ';'
    ;

arrayModifiers
    : sppOrdered pickBy orderKey=Identifier uniqueModifier?
    | uniqueModifier
    ;

sppOrdered : {"ordered".equals(getCurrentToken().getText())}? Identifier;

variableDeclaratorId
    :   Identifier ('[' ']')*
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
    : (primitiveType | entitytype) Identifier '=' Identifier ';'
    ;

mapExpression
    : Identifier '=' expression ';'
    ;

takeall
    : 'takeall'
    ;

mapsame
    : 'mapsame'
    ;

scenario
    : readonlyModifier? 'Scenario' autosort? serviceDefinition '{' scenarioDeclaration '}'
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
    | pickLocal ';'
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

// Type x = pick coll by field = expr [and field = expr]...; the words are contextual, so pick, first,
// last, by and and stay usable as names.
pickLocal
    : Identifier Identifier '=' pickWord pickMode? pickSource pickBy pickKey (pickAnd pickKey)*
    ;

pickWord : {getCurrentToken().getText().equals("pick")}? Identifier;
pickMode : {getCurrentToken().getText().equals("first") || getCurrentToken().getText().equals("last")}? Identifier;
pickSource : Identifier ('.' Identifier)*;
pickBy : {getCurrentToken().getText().equals("by")}? Identifier;
pickAnd : {getCurrentToken().getText().equals("and")}? Identifier;
pickKey : Identifier '=' expression;

calculationCase
    : ('case' expression | 'default') ':' calculationStatement*
    ;

calculationLocal
    : (primitiveType numericPrecision? | Identifier) ('[' ']')? Identifier ('=' expression)? (',' Identifier ('=' expression)?)*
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
    : Identifier ':' expression
    ;

calculationFunction
    : Identifier '(' expression (',' expression)* ')'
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
    : queryKey roletype Identifier?
    | type Identifier?
    | roletype Identifier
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
    : (atomiccall | serialgroup | parallelgroup | scenarioIf | transactionStatements)*
    ;
serialgroup
    : 'serial' '{' (atomiccall | serialgroup | parallelgroup | scenarioIf | transactionStatements)* '}'
    ;
parallelgroup
    : 'parallel' '{' (atomiccall | serialgroup | parallelgroup | scenarioIf | transactionStatements)* '}'
    ;

scenarioIf
    : 'if' '(' expression ')' scenarioBranch ('else' (scenarioBranch | scenarioIf))?
    ;

scenarioBranch
    : '{' (atomiccall | serialgroup | parallelgroup | transactionStatements | scenarioIf)* '}'
    ;

transactionStatements
    : 'transaction' transactionPropagation? '{' (atomiccall | serialgroup | transactionStatements | scenarioIf)* '}' transactionFailure?
    ;

transactionFailure
    : {getCurrentToken().getText().equals("fail")}? Identifier ('(' qualifiedName ')')? '{' (atomiccall | serialgroup | parallelgroup | transactionStatements | scenarioIf)* '}'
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
    : Identifier
    | qualifiedName '=' readConstant
    ;

readConstant
    : Identifier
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
