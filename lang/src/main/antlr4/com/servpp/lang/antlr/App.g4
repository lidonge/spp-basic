grammar App;
import JavaExpr;

program
    : serviceDomain ruleBlock* EOF
    ;
serviceDomain
    : 'domain' domainName ';'
    ;

domainName
    : Identifier
    ;

// Keywords are contextual: wherever a business name stands, any keyword is a legal name (see Spp.g4).
nameKeyword
    @after { flattenKeyword(_localctx); }
    : OtherKeyword
        | 'domain' | 'decimal' | 'default' | 'as' | 'long' | 'after' | 'bind' | 'services' | 'on' | 'to'
    | 'for' | 'header' | 'at' | 'system' | 'idempotency' | 'before' | 'insert' | 'update' | 'using'
    | 'scope' | 'transactions' | 'saga' | 'resource' | 'mode' | 'key' | 'ordinaryUpdates' | 'requests'
    | 'retention' | 'duplicateWindow' | 'number' | 'defaultLocale' | 'supportedLocales' | 'application'
    | 'by' | 'participant' | 'facts' | 'identity' | 'existing' | 'web' | 'examples' | 'tables' | 'table'
    | 'independent' | 'performers' | 'inline' | 'in' | 'current' | 'snapshot' | 'auto' | 'prefix'
    | 'foreignkey' | 'references' | 'primarykey' | 'unique' | 'index' | 'notnull' | 'extends' | 'primary'
    | 'map' | 'quantumStore' | 'attribute' | 'phy' | 'constants' | 'numeric' | 'config' | 'backend'
    | 'adapter' | 'coordinator' | 'xa' | 'tcc' | 'quantum' | 'repository' | 'endpoint' | 'timeoutMillis'
    | 'remote' | 'numberType' | 'minValue' | 'maxValue' | 'scale' | 'Default' | 'local' | 'out' | 'commit'
    | 'async' | 'asycn' | 'reservation' | 'optional' | 'persist' | 'compensate' | 'remoteCompensate'
    | 'irreversible' | 'business' | 'duplicate' | 'window' | 'compareVersion' | 'advanceVersion'
    | 'insertIfAbsent' | 'upsert' | 'delete' | 'reserve' | 'confirm' | 'cancel'
    | 'transaction' | 'db' | 'require' | 'replace' | 'with' | 'override'
    | 'resources' | 'deploy' | 'environment' | 'domainRoute' | 'boolean' | 'char' | 'String' | 'DateTime'
    | 'short' | 'int' | 'float' | 'double' | 'BigDecimal' | 'BigInteger'
    ;

ruleBlock
    : annotateDefine* annotatableRule
    | annotate
    | legacyForm
    | formHeader
    | replyTemplate
    | replyFormat
    | pushdown
    | pushGroup
    | pushGroupValue
    | arrayBinding
    | pushRollbackCheck
    | pushdownCheck
    | schedule
    | decimalRepresentation
    | nullableFields
    | hostedSetting
    ;

// Explicit hosted-runtime options (A-241, owner 12-09: every optimisation is a documented APP key), e.g.
// hosted.book.layout = static; hosted.book.band = 50.00 : 150.00; the value is the joined token text.
hostedSetting
    : {"hosted".equals(getCurrentToken().getText()) && ".".equals(_input.LT(2).getText())}?
      keys+=Identifier ('.' keys+=Identifier)+ '=' (values+=~';')+ ';'
    ;

nullableFields
    : {"nullable".equals(getCurrentToken().getText())}? Identifier fields+=qualifiedName (',' fields+=qualifiedName)* ';'
    ;

decimalRepresentation
    : 'decimal' defaultType='default'? '(' decimalPrecision=IntegerLiteral ',' decimalScale=IntegerLiteral ')'
      'as' representation=('long' | Identifier) ';'
    | 'decimal' storedFields+=qualifiedName (',' storedFields+=qualifiedName)* 'as' representation=('long' | Identifier)
      '(' decimalPrecision=IntegerLiteral ',' decimalScale=IntegerLiteral ')' ';'
    ;

pushRollbackCheck
    : {"rollback".equals(getCurrentToken().getText())}? Identifier check=Identifier 'after' trigger=Identifier ';'
    ;

arrayBinding
    : 'bind' fields+=qualifiedName (',' fields+=qualifiedName)* ':' implementation=Identifier ';'
    | 'bind' (fields+=qualifiedName (',' fields+=qualifiedName)*
             | rowType=Identifier {"rows".equals(getCurrentToken().getText())}? Identifier)
      {getCurrentToken().getText().equals("implementation")}? Identifier implementationClass=StringLiteral
      ('{' (paramNames+=Identifier ':' paramValues+=StringLiteral ';')* '}')? ';'?
    ;

pushGroup
    : {"push".equals(getCurrentToken().getText()) && "group".equals(_input.LT(2).getText())}?
      Identifier Identifier name=Identifier 'services' members+=Identifier (',' members+=Identifier)*
      ({"encoding".equals(getCurrentToken().getText())}? Identifier codec=Identifier)? ';'
    ;

pushdownCheck
    : {"check".equals(getCurrentToken().getText()) && "pushdown".equals(_input.LT(2).getText())
        && "strict".equals(_input.LT(3).getText())}? Identifier Identifier Identifier ';'
    ;

pushGroupValue
    : {"group".equals(getCurrentToken().getText()) && "value".equals(_input.LT(2).getText())}?
      Identifier Identifier groupName=Identifier valueType=Identifier 'on' ownerType=Identifier '.' key=Identifier ';'
    ;

schedule
    : {"schedule".equals(getCurrentToken().getText())}? Identifier scheduled=Identifier
      (argumentList='(' (participants+=scheduleParticipant (',' participants+=scheduleParticipant)*)? ')')?
      ('after' triggers+=Identifier (',' triggers+=Identifier)*
      | {"continuous".equals(getCurrentToken().getText())}? Identifier) ';'
    ;

scheduleParticipant
    : {getCurrentToken().getText().matches("\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*")}? .
    ;

pushdown
    : {"pushdown".equals(getCurrentToken().getText())}? Identifier calculate=Identifier
      'to' pool=Identifier ';'
    ;

annotatableRule
    : header
    | primary
    | scope
    | phy
    | quantumStore
    | map
    | services
    | tables
    | examples
    | web
    | applicationDeployment
    | rolePlay
    | localServiceBinding
    | internationalization
    | requestPolicy
    | transactionPolicy
    | blankPolicy
    | stringCollation
    | propertyTrackingPolicy
    | systemServices
    | technicalServices
    | serviceInterception
    | serialRule
    ;

legacyForm
    : {"form".equals(getCurrentToken().getText())}? Identifier name=Identifier ('for' role=Identifier)? 'as' code=StringLiteral
      {"length".equals(getCurrentToken().getText())}? Identifier size=IntegerLiteral
      '{' ('header' shared=Identifier ';')? formItem+ '}'
    ;

formHeader
    : {"formHeader".equals(getCurrentToken().getText())}? Identifier name=Identifier '{' formItem+ '}'
    ;

formItem
    : name=Identifier ('at' pos=IntegerLiteral)?
      ({"occurs".equals(getCurrentToken().getText())}? Identifier count=IntegerLiteral)?
      ({"width".equals(getCurrentToken().getText())}? Identifier size=IntegerLiteral
       ('decimal' '(' decimalPrecision=IntegerLiteral ',' decimalScale=IntegerLiteral ')'
        | {"date".equals(getCurrentToken().getText())}? date=Identifier)? ';'
       | '{' formItem+ '}')
    ;

technicalServices
    : {getCurrentToken().getText().equals("technical")}? Identifier 'services' '{' (Identifier ';')+ '}'
    ;

systemServices
    : 'system' 'services' '{' systemServiceSwitch+ '}'
    ;

systemServiceSwitch
    : (Identifier | 'idempotency') ':' BooleanLiteral ';'
    ;

serviceInterception
    : {getCurrentToken().getText().equals("intercept")}? Identifier interceptionTargets '{' interceptionHook+ '}'
    ;

interceptionTargets : 'services' | Identifier (',' Identifier)*;
interceptionHook : interceptionPhase ':' Identifier (',' Identifier)* ('->' target=Identifier)? ';';
interceptionPhase : 'before' | 'after' | 'insert' | 'update' | Identifier;

serialRule
    : {getCurrentToken().getText().equals("serial")}? Identifier name=Identifier
      'using' engine=Identifier
      '{' serialItem* '}'
    ;
serialItem
    : 'scope' (scopeFields+=Identifier (',' scopeFields+=Identifier)*)? ';'
    | {getCurrentToken().getText().equals("range")}? Identifier SerialRange ({getCurrentToken().getText().equals("wrap")}? Identifier)? ';'
    | {getCurrentToken().getText().equals("format")}? Identifier StringLiteral ';'
    | {getCurrentToken().getText().equals("gapless")}? Identifier ';'
    ;
SerialRange : [0-9]+ '..' [0-9]+ ;

phyTechnicalService
    : {getCurrentToken().getText().equals("technical")}? Identifier
      {getCurrentToken().getText().equals("service")}? Identifier Identifier
      '{' phyTechnicalImplementation phyConfig* '}'
    ;
phyTechnicalImplementation
    : {getCurrentToken().getText().equals("implementation")}? Identifier ':' StringLiteral ';'
    ;

transactionPolicy
    : 'transactions' '{' ('default' ('at' | 'saga') 'resource' Identifier ';'
      | 'mode' ':' transactionMode ';' 'resource' ':' Identifier ';') ordinaryUpdateScheduling? '}'
    | 'transactions' '{' ordinaryUpdateScheduling '}'
    ;

blankPolicy
    : {"blank".equals(getCurrentToken().getText())}? Identifier qualifiedName? '{'
      {"read".equals(getCurrentToken().getText())}? Identifier ':' reads+=blankForm (',' reads+=blankForm)* ';'
      {"write".equals(getCurrentToken().getText())}? Identifier ':' written=blankForm ';'
      (keyMark='key' ';')? '}'
    ;

blankForm : NullLiteral | StringLiteral | Identifier;

stringCollation
    : {"collation".equals(getCurrentToken().getText())}? Identifier sequence=Identifier ';'
    ;

propertyTrackingPolicy
    : {getCurrentToken().getText().equals("propertyTracking")}? Identifier ':' BooleanLiteral ';'
    ;

ordinaryUpdateScheduling : 'ordinaryUpdates' ':' Identifier ';';

requestPolicy
    : 'requests' '{' ('idempotency' 'retention' requestDuration ';' | 'duplicateWindow' requestDuration ';')* '}'
    ;

requestDuration : StringLiteral | IntegerLiteral Identifier;

replyTemplate
    : {"template".equals(getCurrentToken().getText())}? Identifier key=replyIdentifier '=' StringLiteral ';'
    ;

replyFormat
    : {"format".equals(getCurrentToken().getText())}? Identifier target=replyField '='
      (key=replyIdentifier '(' (replyArgument (',' replyArgument)*)? ')' | source=replyField) ';'
    ;

replyField : replyIdentifier '.' replyIdentifier ('.' replyIdentifier)*;
replyArgument : name=replyIdentifier ':' replyField;
// APP keywords can still name SPP fields and template placeholders in a reply declaration.
replyIdentifier
    : Identifier
    | {getCurrentToken().getType() != Identifier
        && Character.isJavaIdentifierStart(getCurrentToken().getText().codePointAt(0))
        && getCurrentToken().getText().codePoints().allMatch(Character::isJavaIdentifierPart)}? .
    ;
localePresentation
    : {"presentation".equals(getCurrentToken().getText())}? Identifier locale=StringLiteral '{'
      (kind+='number' ':' pattern+=StringLiteral ';'
      | {"date".equals(getCurrentToken().getText())}? kind+=Identifier ':' pattern+=StringLiteral ';')+ '}'
    ;

internationalization
    : 'i18n' '{' 'defaultLocale' StringLiteral ';' 'supportedLocales' StringLiteral (',' StringLiteral)* ';' localePresentation* '}'
    ;

applicationDeployment
    : 'application' Identifier '{' (deployDomain | deploymentEnvironment)+ '}'
    ;

// Contextual keywords keep this provisional syntax local to the declaration.
rolePlay
    : {"play".equals(getCurrentToken().getText())}? Identifier role=Identifier
      'by' providerDomain=Identifier '.' providerType=Identifier '{' rolePlayField+ '}'
    ;

rolePlayField
    : consumer=Identifier '=' provider=Identifier ('{' playCodeEntry+ '}')? ';'
    ;

playCodeEntry
    : member=Identifier ':' StringLiteral (',' StringLiteral)* ';'
    ;

localServiceBinding
    : 'bind' Identifier 'to' qualifiedName (';' | '{' localParticipantBinding+ '}')
    ;

localParticipantBinding
    : 'participant' IntegerLiteral 'facts' '(' Identifier (',' Identifier)* ')' ('identity' '(' qualifiedName (',' qualifiedName)* ')')? 'existing'? ';'
    ;

web
    : 'web' '{' webEntry* '}'
    ;
webEntry : Identifier (Identifier | StringLiteral) ';';

examples
    : 'examples' '{' exampleRun* '}'
    ;
exampleRun
    : exampleAction Identifier exampleFault? exampleBarrier? exampleRestart? exampleJdbcFault? ';'
    ;

exampleJdbcFault
    : jdbcFaultAction jdbcFaultPoint Identifier
    ;
jdbcFaultAction : Identifier;
jdbcFaultPoint : Identifier;

exampleRestart
    : restartAction Identifier 'using' (qualifiedName | StringLiteral)
    ;
restartAction
    : Identifier
    ;

exampleBarrier
    : barrierAction 'before' Identifier IntegerLiteral
    ;
barrierAction
    : Identifier
    ;

exampleFault
    : {!"jdbcFault".equals(_input.LT(1).getText())}? faultAction faultTiming Identifier
      ('after' Identifier)? faultRepetition?
    ;
faultRepetition : Identifier IntegerLiteral;
faultAction
    : Identifier
    ;
faultTiming
    : 'before'
    | 'after'
    | Identifier
    ;

exampleAction
    : Identifier
    ;

tables
    : 'tables' Identifier '{' annotateTableDefine* '}'
    ;

annotateTableDefine
    : annotateDefine* tableDefine
    ;

tableDefine
    : 'table' Identifier  '(' identifyList ')' '{' (columnDefine | keyDefine | autoNumberDefine | roleStorageDefine | roleIdentityDefine | performerStorageDefine | concurrencyDefine | readCacheDefine | consistencyDefine | storageDefine)* '}'
    ;

roleIdentityDefine : 'identity' 'independent' ';';

/** Per-table concurrency control: {@code concurrency: snapshot;} keeps the snapshot image; the default is a version column. */
concurrencyDefine : {getCurrentToken().getText().equals("concurrency")}? Identifier ':' value=(Identifier | 'snapshot') ';';

/** Per-table read cache (A-450, A-213): {@code readCache: invocation;} reuses rows read by primary key within one invocation; {@code caffeine} / {@code valkey} name a shared cache. Default: off. */
readCacheDefine : {getCurrentToken().getText().equals("readCache")}? Identifier ':' value=Identifier ';';

/** Per-table PostgreSQL storage parameters: {@code storage: fillfactor=70, autovacuum_vacuum_threshold=200;}. Names are whitelisted. */
storageDefine : {getCurrentToken().getText().equals("storage")}? Identifier ':' storageParam (',' storageParam)* ';';
storageParam : name=Identifier '=' value=(IntegerLiteral | FloatingPointLiteral | BooleanLiteral);

consistencyDefine : {getCurrentToken().getText().equals("consistency")}? Identifier ':' value=Identifier ';';

performerStorageDefine : 'performers' ('inline' | 'in' Identifier) ';';

roleStorageDefine : ('current' | 'snapshot') '(' qualifiedName (',' qualifiedName)* ')' ';';

autoNumberDefine
    : 'auto' qualifiedName ('prefix' StringLiteral
        | {getCurrentToken().getText().equals("serial")}? Identifier source=Identifier
        | {getCurrentToken().getText().equals("context")}? Identifier source=Identifier) ';'
    ;

keyDefine
    : primaryKeyDefine
    | foreignKeyDefine
    | indexDefine
    ;

foreignKeyDefine
    : 'foreignkey' '(' qualifiedItemList ')' foreignKeyReferences? ';'
    ;

foreignKeyReferences
    :'references' Identifier
    ;

primaryKeyDefine
    : 'primarykey' '(' qualifiedItemList ')' ';'
    ;

indexDefine
    : unique='unique'? 'index' Identifier? '(' qualifiedItemList ')' ';'
    ;

qualifiedItemList
    : qualifiedItem (',' qualifiedItem)*
    ;

qualifiedItem
    : qualifiedName
    ;

identifyList
    : identifyItem (',' identifyItem )*
    ;

identifyItem
    : Identifier
    ;

columnDefine
    : columnModifier+ columnType columnName ';'
    ;

columnName
    : Identifier
    ;

columnModifier
    : 'primarykey' #columnPrimaryKey
    | NullLiteral #columnNullalbe
    | 'notnull' #columnNotnull
    ;

columnType
    : columnTypePrimitiveType  columnTypePrecisionScale?
    ;

columnTypePrecisionScale
    : '(' columnTypePrecision (',' columnTypeScale )?')'
    ;

columnTypePrecision
    : IntegerLiteral
    ;

columnTypeScale
    : IntegerLiteral
    ;

columnTypePrimitiveType
    : primitiveType
    ;

annotate
    : annotateDefine+ '{' annotateBody '}'
    ;

annotateDefine
    : '@' Identifier annotateParameterDefine?
    ;

annotateParameterDefine
    : '(' (annotateParameter (',' annotateParameter)*)? ')'
    ;

annotateParameter
    : Identifier '=' StringLiteral
    ;

annotateBody
    : (annotateBodyIdentifier ';' | replyFormat)* annotate*
    ;

annotateBodyIdentifier
    : Identifier
    ;
header
    : 'header' Identifier ('extends' extendsHeaders)? '{' (headerFieldDefine ';')* '}'
    ;

extendsHeaders
    : Identifier (',' Identifier)*
    ;
primary
    : 'primary' '{' (primaryQualified ';')* '}'
    ;

primaryQualified
    : qualifiedName
    ;
scope
    : 'scope' '{' scopeDefine '}'
    ;

map
    : 'map' Identifier mapParameters? '{' mapItem* '}'
    ;

mapParameters
    : '(' mapParameterIdentifier (',' mapParameterIdentifier)* ')'
    ;

mapParameterIdentifier
    : Identifier
    ;
mapItem
    : Identifier '=' sqlType Identifier? ';'
    ;

quantumStore
    : 'quantumStore' Identifier '{' quantumStoreItem* '}'
    ;

quantumStoreItem
    : 'attribute' qualifiedName quantumAccountKey? ';'
    ;

/** {@code account Owner.field}: the business account field of the attribute's positions (technical account numbers). */
quantumAccountKey
    : {getCurrentToken().getText().equals("account")}? Identifier qualifiedName
    ;

phy
    : 'phy' '{' phyItem* '}'
    ;

phyItem
    : phyBackend
    | phyTechnicalService
    | phyRemoteAdapter
    | phyRepositoryAdapter
    | phyQuantumStoreAdapter
    | phyGlobalConfig
    | blankPolicy
    | phyNumericBinding
    | phyTranslations
    | phyNumericRules
    | phyI18nResources
    | phyEnvironment
    | phySharedEnvironment
    | phyDomainRoute
    ;

phyTranslations
    : 'constants' StringLiteral '{' (Identifier '=' phyConfigValue ';')* '}'
    ;

phyNumericBinding
    : 'numeric' numericTypeName 'as' numericTypeName ('using' qualifiedName)? ';'
    ;

phyGlobalConfig
    : 'config' phyConfigName '=' phyConfigValue ';'
    ;

phyBackend
    : 'backend' phyBackendName ('{' phyBackendItem* '}')? ';'?
    ;

phyBackendName
    : Identifier
    | StringLiteral
    ;

phyBackendItem
    : phyBackendAdapter
    | phyBackendCoordinator
    | phyBackendQuantumStore
    | phyBinding
    | phyConfig
    ;

phyBackendAdapter
    : 'adapter' phyAdapterName ';'
    ;

phyBackendCoordinator
    : 'coordinator' phyAdapterName ';'
    ;

phyBinding
    : phyBindingKind Identifier? ';'
    ;

phyBindingKind
    : 'at'
    | 'xa'
    | 'tcc'
    | 'quantum'
    | 'saga'
    | 'repository'
    ;

phyBackendQuantumStore
    : 'quantumStore' Identifier ';'
    ;

phyConfig
    : 'config' phyConfigName '=' phyConfigValue ';'
    ;

phyConfigName
    : 'default'
    | 'coordinator'
    | 'endpoint'
    | 'timeoutMillis'
    | Identifier
    | 'table'
    | 'quantumStore'
    | 'repository'
    ;

phyConfigValue
    : StringLiteral
    | Identifier
    | IntegerLiteral
    | FloatingPointLiteral
    | BooleanLiteral
    ;

phyRemoteAdapter
    : 'remote' Identifier '{' phyRemoteAdapterName? phyRemoteConfig* '}' ';'?
    ;

phyRemoteAdapterName
    : 'adapter' phyAdapterName ';'
    ;

phyAdapterName
    : Identifier
    | StringLiteral
    ;

phyRemoteConfig
    : 'config' phyConfigName '=' phyConfigValue ';'
    ;

phyRepositoryAdapter
    : 'repository' Identifier '{' phyRepositoryAdapterName? phyRepositoryConfig* '}' ';'?
    ;

phyRepositoryAdapterName
    : 'adapter' phyAdapterName ';'
    ;

phyRepositoryConfig
    : 'config' phyConfigName '=' phyConfigValue ';'
    ;

phyQuantumStoreAdapter
    : 'quantumStore' Identifier '{' phyQuantumStoreAdapterName? phyQuantumStoreItem* '}' ';'?
    ;

phyQuantumStoreAdapterName
    : 'adapter' phyAdapterName ';'
    ;

phyQuantumStoreItem
    : phyQuantumStoreConfig
    | phyQuantumDefinition
    ;

phyQuantumStoreConfig
    : 'config' phyConfigName '=' phyConfigValue ';'
    ;

phyQuantumDefinition
    : 'quantum' StringLiteral '{' phyQuantumDefinitionItem* '}'
    ;

phyQuantumDefinitionItem
    : phyQuantumNumberType
    | phyQuantumMinValue
    | phyQuantumMaxValue
    | phyQuantumScale
    ;

phyQuantumNumberType
    : 'numberType' Identifier ';'
    ;

phyQuantumMinValue
    : 'minValue' StringLiteral ';'
    ;

phyQuantumMaxValue
    : 'maxValue' StringLiteral ';'
    ;

phyQuantumScale
    : 'scale' IntegerLiteral ';'
    ;

sqlType
    : sqlTypeNotnull? sqlTypePrimitiveType sqlTypeLength?
    ;

sqlTypePrimitiveType
    : primitiveType
    ;

sqlTypeNotnull
    : 'notnull'
    ;

sqlTypeLength
    : '(' precision (',' scale)?')'
    ;

precision
    : IntegerLiteral
    ;

scale
    : IntegerLiteral
    ;

headerFieldDefine
    : headerFieldModifier* headerFieldDefinePrimitiveType headerFieldDefineIdentifier defaultValue? override?
    ;

headerFieldDefinePrimitiveType
    : primitiveType
    ;

headerFieldDefineIdentifier
    : Identifier
    ;

headerFieldModifier
    : 'notnull' # HeaderFieldModifierNotNull
    | 'unique' # HeaderFieldModifierUnique
    ;

defaultValue
    : '(' 'Default' '=' defaultValueliteral ')'
    ;

defaultValueliteral
    : '-'? literal
    ;
override
    : '=' Identifier
    ;
scopeDefine
    : (localBody | remoteBody)*
    ;

localBody
    : 'local' scopeParameter? '{' scopeItem* '}'
    ;

remoteBody
    : 'remote' scopeParameter? '{' scopeItem* '}'
    ;
scopeParameter
    : '(' inParameter ',' outParameter ')'
    ;

inParameter
    : 'in' Identifier
    ;

outParameter
    : 'out' Identifier
    ;

scopeItem
    : scopeModifier* scopeItemIdentifier ';'
    | tccResourceBlock scopeItemIdentifier ';'
    ;

scopeItemIdentifier
    : Identifier
    | 'commit'
    ;

scopeModifier
    : ('async' | 'asycn') # asycnModifier
    | transactionModifier # transModifier
    | 'resource' '(' Identifier (',' qualifiedName (',' qualifiedName)*)? ')' # resourceModifier
    | 'reservation' '(' qualifiedName '->' qualifiedName ')' # tccReservationModifier
    | 'snapshot' '(' (snapshotTiming ',')? snapshotTarget (',' snapshotTarget)* ')' snapshotUsing? # snapshotModifier
    | 'repository' resultName=qualifiedName repositoryWhere? repositoryFirst? repositoryUsing? ('for' 'update')? optionalWord='optional'? repositoryKeyInterception? # repositoryQueryModifier
    | {getCurrentToken().getText().equals("query")}? Identifier resultName=qualifiedName 'using' provider=Identifier reference=StringLiteral # queryBindingModifier
    | 'persist' persistTarget=qualifiedName persistenceOperation persistKeysWord '(' keyColumns+=Identifier (',' keyColumns+=Identifier)* ')' # persistWriteModifier
    | 'repository' '(' Identifier 'by' 'index' Identifier ')' repositoryUsing? # repositoryByIndexModifier
    | 'repository' '(' Identifier 'by' Identifier ')' repositoryUsing? # repositoryByForeignTypeModifier
    | 'repository' '(' Identifier ')' repositoryUsing? # repositoryByTypeModifier
    | 'compensate' '(' Identifier (',' Identifier)* ')' # compensateModifier
    | 'remoteCompensate' '(' Identifier (',' Identifier)* ')' # remoteCompensateModifier
    | 'irreversible' # irreversibleModifier
    | 'idempotency' 'business' # businessIdempotencyModifier
    | ('idempotency' | 'duplicate') 'key' '(' keyPaths+=qualifiedName (',' keyPaths+=qualifiedName)* ')' 'facts' '(' factPaths+=qualifiedName (',' factPaths+=qualifiedName)* ')' ('window' requestDuration)? # declaredIdempotencyModifier
    | 'optional' # optionalRepositoryModifier
    | 'number' '(' qualifiedName ',' StringLiteral ')' # businessNumberModifier
    | 'compareVersion' '(' qualifiedName (',' qualifiedName)? ')' advance='advanceVersion'? # persistenceVersionModifier
    ;

repositoryWhere
    : {getCurrentToken().getText().equals("where")}? Identifier '(' queryTerm (queryAnd queryTerm)* ')'
    ;

repositoryFirst
    : {getCurrentToken().getText().equals("first")}? Identifier IntegerLiteral ({getCurrentToken().getText().equals("descending")}? descendingWord=Identifier)?
    ;

queryAnd
    : {getCurrentToken().getText().equals("and")}? Identifier
    ;

persistKeysWord
    : {getCurrentToken().getText().equals("keys")}? Identifier
    ;

queryTerm
    : column=qualifiedName op=('==' | '>' | '>=' | '<' | '<=') value=qualifiedName # queryComparison
    | column=qualifiedName 'in' value=qualifiedName # queryIn
    | '(' leftColumns+=qualifiedName (',' leftColumns+=qualifiedName)+ ')' op=('>' | '>=' | '<' | '<=')
        '(' rightValues+=qualifiedName (',' rightValues+=qualifiedName)+ ')' # queryTuple
    ;

persistenceOperation
    : 'insertIfAbsent'
    | 'insert'
    | 'update'
    | 'upsert'
    | 'delete'
    ;

tccResourceBlock
    : 'tcc' 'resource' '(' Identifier ')' '{' tccResourceBlockItem* '}'
    ;

tccResourceBlockItem
    : 'reserve' qualifiedName '->' qualifiedName ';' # tccResourceBlockReserve
    | 'confirm' Identifier ';' # tccResourceBlockConfirm
    | 'cancel' Identifier ';' # tccResourceBlockCancel
    | 'snapshot' '(' (snapshotTiming ',')? snapshotTarget (',' snapshotTarget)* ')' snapshotUsing? ';'? # tccResourceBlockSnapshot
    ;

snapshotTarget
    : Identifier '.' qualifiedName # namedSnapshotTarget
    | 'current' '(' qualifiedName ')' # currentSnapshotTarget
    | 'transaction' # transactionSnapshotTarget
    | Identifier 'by' 'index' Identifier # inferredSnapshotByIndexTarget
    | Identifier 'by' Identifier # inferredSnapshotByTypeTarget
    | Identifier # inferredSnapshotTarget
    ;

snapshotTiming
    : 'before'
    | 'after'
    | 'commit'
    ;

snapshotUsing
    : 'using' Identifier
    ;

repositoryUsing
    : 'using' Identifier
    ;

repositoryKeyInterception
    : {getCurrentToken().getText().equals("intercept")}? Identifier 'key' '{' repositoryKeyRewrite+ '}'
    ;

repositoryKeyRewrite
    : qualifiedName '=' repositoryKeyTerm ('+' repositoryKeyTerm)* ';'
    ;

repositoryKeyTerm
    : StringLiteral
    | qualifiedName
    ;

transactionModifier
    : 'tcc'
    | 'saga'
    | 'at'
    | 'quantum'
    | 'db'
    ;

services
    : 'services' '{' service* '}'
    ;

service
    : Identifier '{' serviceBody '}'
    ;

serviceBody
    : serviceStatement *
    ;

serviceStatement
    : requireStatement
    | expressionStatement
    ;

requireStatement
    : 'require' '(' expression ',' (StringLiteral | qualifiedName) ')' ';'
    ;

expressionStatement
    : expression ';'
    ;

phyNumericRules : 'numeric' '{' phyNumericRule* '}';
phyNumericRule
    : 'replace' numericSpecification 'with' numericSpecification ('using' adapter=qualifiedName)? ';'
    | 'override' qualifiedName 'with' numericSpecification ('using' adapter=qualifiedName)? ';'
    ;
numericTypeName : numberType | qualifiedName | Identifier ('.' Identifier)* '.' numberType;
numericSpecification : numericTypeName ('(' IntegerLiteral ',' IntegerLiteral ')')?;
phyI18nResources : 'i18n' '{' 'resources' ':' StringLiteral ';' ('defaultLocale' ':' StringLiteral ';')? localePresentation* '}';

transactionMode : Identifier | StringLiteral | 'at' | 'saga';
deployDomain : 'deploy' Identifier ';';
deploymentEnvironment : 'environment' Identifier '{' (deployDomain | transactionPolicy | deploymentQuantum)+ '}';
deploymentQuantum : 'quantum' '{' 'system' ':' Identifier ';' 'resource' ':' Identifier ';'
    ({getCurrentToken().getText().equals("writeStrategy")}? Identifier ':' strategy=Identifier ';')? '}';
phyEnvironment
    : 'environment' Identifier phyInherits? '{' phyItem* '}'
    | 'environment' Identifier phyInherits ';'
    ;
// A shared environment is declared once, anywhere in the project, and takes effect only where an environment inherits it.
phySharedEnvironment
    : {"shared".equals(getCurrentToken().getText())}? Identifier 'environment' Identifier phyInherits? '{' phyItem* '}'
    ;
phyInherits : {"inherits".equals(getCurrentToken().getText())}? Identifier parents+=Identifier (',' parents+=Identifier)* ;

phyDomainRoute : 'domainRoute' Identifier '{' 'endpoint' ':' StringLiteral ';' ('timeoutMillis' ':' IntegerLiteral ';')? '}';
