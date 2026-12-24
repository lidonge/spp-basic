domain shelf;
application shelfApp { environment testing { deploy shelf; transactions { mode: LOCAL; resource: fxDb; } } }
tables entities {
    table OWNER(Owner) { primarykey(Owner.code); }
    table DOC(Doc) { readCache: caffeine; primarykey(Doc.code); foreignkey(Doc.owner) references Owner; }
}
transactions { default at resource fxDb; }
play Page by shelf.Doc { code = code; title = title; owner = owner; kind = kind; stamped = stamped; zero = zero; past = past; missing = missing; }
scope { local { plant; touch; rename; peek; } }
