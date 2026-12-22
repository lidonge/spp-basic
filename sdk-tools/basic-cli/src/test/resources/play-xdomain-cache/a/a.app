domain a;
application twoApp { environment testing { deploy a; deploy b; transactions { mode: LOCAL; resource: twoDb; } } }
transactions { default at resource twoDb; }
tables entities { table POCKET(Pocket) { readCache: caffeine; primarykey(Pocket.account); } }
scope { local { at resource(twoDb) persist pocket insert keys (account) insertPocket; openPocket; showPocket; touchPocket; } }
