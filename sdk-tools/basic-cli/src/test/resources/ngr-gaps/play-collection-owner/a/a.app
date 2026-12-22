domain a;
application twoApp { environment testing { deploy a; deploy b; transactions { mode: LOCAL; resource: twoDb; } } }
transactions { default at resource twoDb; }
tables entities { table POCKET(Pocket) { primarykey(Pocket.account); } }
scope { local { openPocket; showPocket; place; putBlock; } }
quantumStore q { attribute Pocket.balance account Pocket.account; attribute Block.blocked; }
