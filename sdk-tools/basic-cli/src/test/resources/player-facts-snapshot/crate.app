domain crate;
application crateApp { environment testing { deploy crate; transactions { mode: LOCAL; resource: fxDb; } } }
tables entities { table BOX(Box) { primarykey(Box.code); } }
transactions { default at resource fxDb; }
play Lid by crate.Box { code = code; label = label; tag = tag; marks = marks; }
scope { local { plant; mark; peek; } }
