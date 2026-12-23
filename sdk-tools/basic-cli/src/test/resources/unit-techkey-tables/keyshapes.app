domain keyshapes;
application keyShapes { environment testing { deploy keyshapes; transactions { mode: LOCAL; resource: shapeDb; } } }
transactions { default at resource shapeDb; }
tables entities {
    table OWNERS(Owner) { primarykey(Owner.ownerCode); }
}
tables roles {
    table PLAIN(Plain) { primarykey notnull String plainRowId; }
    table NARROW(Narrow) { primarykey notnull String(1) narrowRowId; }
    table PAIR(Pair) { primarykey notnull String(2) pairRowId; }
    table COUNTED(Counted) { primarykey notnull long countedRowNo; }
    table NOTED(Noted) { primarykey notnull String notedRowId; null String(20) note; }
    table INDEPENDENT(Independent) { primarykey notnull String independentRowId; identity independent; }
    table OWNED(Owned) { primarykey(Owned.owner); foreignkey(Owned.owner) references Owner; }
    table BUSINESS(Business) { primarykey(Business.code); }
    table COMPOSITE(Composite) { primarykey(Composite.code, Composite.line); }
}
scope { local { movePlain; findBusiness; showBusiness; } }
