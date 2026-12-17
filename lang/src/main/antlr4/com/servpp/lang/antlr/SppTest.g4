grammar SppTest;

suite : 'domain' ID ';'? ('application' ID ';'?)? ('datasource' STRING ';'?)? (fixture | test)+ EOF;
fixture : 'fixture' ID '{' statement+ '}';
test : ('unit' 'test' STRING 'for' qualified | 'test' STRING 'scenario' qualified)
       '{' cases? statement+ '}';
cases : 'cases' '(' ID (',' ID)* ')' '{' row (';'? row)* ';'? '}' ';'?;
row : '(' value (',' value)* ')';
statement
    : 'given' identifier key? object ';'?                           # Given
    | 'fake' qualified 'returns' object ';'?                        # Fake
    | 'request' qualified? object ({"as".equals(getCurrentToken().getText())}? ID alias=ID)? ';'?                              # Request
    | {"locale".equals(getCurrentToken().getText())}? ID STRING ';'? # Locale
    | 'use' ID ';'?                                                 # Use
    | 'expect' 'accepted' ';'?                                      # Accepted
    | 'expect' 'rejected' ID? ';'?                           # Rejected
    | 'expect' 'transfer' reference '->' reference ':' value ';'?   # Transfer
    | 'expect' 'journal' 'count' NUMBER ';'?                         # Journal
    | 'expect' reference OP value ';'?                              # Compare
    ;

reference : identifier key? '.' path;
path : identifier ('.' identifier | '[' NUMBER ']')*;
key : STRING | identifier | NUMBER;
qualified : identifier ('.' identifier)?;
object : '{' (field ((';' | ',') field)* (';' | ',')?)? '}';
field : (identifier | STRING) ('=' | ':') value;
value : replyValue | STRING | NUMBER | 'true' | 'false' | 'null' | identifier | object | array;
replyValue : 'reply' alias=ID? '.' path;
array : '[' (value (',' value)* ','?)? ']';
identifier : ID | 'domain' | 'application' | 'datasource' | 'fixture' | 'unit' | 'test'
             | 'for' | 'scenario' | 'cases' | 'given' | 'fake' | 'returns'
             | 'request' | 'reply' | 'use' | 'expect' | 'accepted' | 'rejected' | 'transfer'
             | 'journal' | 'count';
OP : '==' | '!=' | '<' | '<=' | '>' | '>=';
NUMBER : '-'? [0-9]+ ('.' [0-9]+)? ([eE] [+-]? [0-9]+)?;
STRING : '"' (~["\\\r\n] | '\\' (["\\/bfnrt] | 'u' HEX HEX HEX HEX))* '"';
fragment HEX : [0-9a-fA-F];
ID : [a-zA-Z_] [a-zA-Z_0-9]*;
WS : [ \t\r\n]+ -> skip;
COMMENT : '//' ~[\r\n]* -> skip;
BLOCK_COMMENT : '/*' .*? '*/' -> skip;
