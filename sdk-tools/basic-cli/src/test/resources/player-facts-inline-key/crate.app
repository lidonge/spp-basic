domain crate;
application crateApp { environment testing { deploy crate; transactions { mode: LOCAL; resource: fxDb; } } }
tables entities { table BOX(Box) { primarykey(Box.tag.code); } }
transactions { default at resource fxDb; }
play Lid by crate.Box { label = label; tag = tag; }
scope { local { plant; mark; } }
