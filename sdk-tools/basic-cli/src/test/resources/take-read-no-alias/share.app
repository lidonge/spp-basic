domain share;
application shareApp { environment testing { deploy share; transactions { mode: LOCAL; resource: fxDb; } } }
tables entities { table BOX(Box) { primarykey(Box.code); } table CRATE(Crate) { primarykey(Crate.code); } }
transactions { default at resource fxDb; }
play Src by share.Box { code = code; tags = tags; marks = marks; }
scope { local { plant; twice; store; look; again; } }
