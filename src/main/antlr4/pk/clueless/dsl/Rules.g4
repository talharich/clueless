/*
 * Grammar for the Clueless rule language.
 *
 * Every rule has the shape
 *     when <condition> [and <condition>]* then <action>
 *
 * The Maven ANTLR plugin generates the parser into package pk.clueless.dsl
 * (taken from this file's folder), so there is no @header here.
 */
grammar Rules;

// ---------- Parser rules ----------

file
    : rule_* EOF
    ;

rule_
    : WHEN condition (AND condition)* THEN action
    ;

condition
    : SIGN SHOWS STRING                          # signShows
    | SIGN MATCHES PATTERN STRING                # signMatches
    | SIGN HAS CODE STRING                       # signHasCode
    | SCRIPT IS IDENT                            # scriptIs
    | LANDMARK IS STRING                         # landmarkIs
    | SCENE SHOWS STRING                         # sceneShows
    | SCENE IS IDENT                             # sceneIs
    | MATCH AGE GT NUMBER YEARS                  # matchAgeOver
    | AGREEING EVIDENCE LT NUMBER AT level       # agreeingEvidenceBelow
    | STRONG CLUES DISAGREE AT level             # cluesDisagree
    ;

action
    : BOOST level place BY NUMBER                # boost
    | RESTRICT level TO place (COMMA place)*     # restrict
    | LOWER lowerTarget BY NUMBER                # lower
    | STOP AT level                              # stopAt
    | REFUSE                                     # refuse
    ;

level
    : PROVINCE
    | CITY
    | AREA
    | ROUTE
    ;

place
    : IDENT
    | STRING
    ;

lowerTarget
    : DISAGREEING CLUES                          # lowerDisagreeingClues
    | MATCH                                      # lowerMatch
    ;

// ---------- Lexer rules ----------
// Keywords come before IDENT so they win when both match.

WHEN       : 'when' ;
THEN       : 'then' ;
AND        : 'and' ;

SIGN       : 'sign' ;
SHOWS      : 'shows' ;
MATCHES    : 'matches' ;
PATTERN    : 'pattern' ;
HAS        : 'has' ;
CODE       : 'code' ;
SCRIPT     : 'script' ;
IS         : 'is' ;
LANDMARK   : 'landmark' ;
SCENE      : 'scene' ;
MATCH      : 'match' ;
AGE        : 'age' ;
YEARS      : 'years' ;
AGREEING   : 'agreeing' ;
EVIDENCE   : 'evidence' ;
AT         : 'at' ;
STRONG     : 'strong' ;
CLUES      : 'clues' ;
DISAGREE   : 'disagree' ;
DISAGREEING: 'disagreeing' ;

BOOST      : 'boost' ;
RESTRICT   : 'restrict' ;
TO         : 'to' ;
LOWER      : 'lower' ;
BY         : 'by' ;
STOP       : 'stop' ;
REFUSE     : 'refuse' ;

PROVINCE   : 'province' ;
CITY       : 'city' ;
AREA       : 'area' ;
ROUTE      : 'route' ;

GT         : '>' ;
LT         : '<' ;
COMMA      : ',' ;

NUMBER     : [0-9]+ ('.' [0-9]+)? ;
STRING     : '"' (~["\\\r\n] | '\\' .)* '"' ;
IDENT      : [A-Za-z_] [A-Za-z0-9_-]* ;

COMMENT    : '#' ~[\r\n]* -> skip ;
WS         : [ \t\r\n]+ -> skip ;

// Anything else becomes a single bad token, so the parser reports it
// instead of the lexer silently dropping it.
ERROR_CHAR : . ;
