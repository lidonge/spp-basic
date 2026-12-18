domain balances;
tables entities { table PURSE(Purse) { primarykey(Purse.label, Purse.slot); } }
quantumStore totals { attribute Purse.available; attribute Purse.reserved; }
transactions { default at resource records; }
scope { local { repository purse where (label == purse.label and slot == purse.slot) using storage findPurse; at resource(records) insertPurse; } }
