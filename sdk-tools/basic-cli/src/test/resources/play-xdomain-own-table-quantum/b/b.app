domain b;
play Payee by a.Pocket { account = account; size = size; }
play Payer by a.Pocket { account = account; size = size; }
transactions { default at resource twoDb; }
tables entities { table B_POCKET(Pocket) { primarykey(Pocket.account); } }
scope { local { at resource(twoDb) persist pocket insert keys (account) insertPocket; openLocal; showPayer; xfer; payOut; } }
