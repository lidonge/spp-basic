domain balances;
tables entities { table PURSE(Purse) { primarykey(Purse.label, Purse.slot); } }
quantumStore totals { attribute Purse.available; attribute Purse.reserved; }
transactions { default at resource records; }
scope { local { at resource(records) insertPurse; } }
