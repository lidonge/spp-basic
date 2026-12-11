domain ledger;
application basicLedger { environment testing { deploy ledger; transactions { mode: LOCAL; resource: ledgerResource; } } }
tables entities { table ACCOUNT(Account) { primarykey(Account.code); index byOwner(Account.owner); } }
transactions { default at resource ledgerResource; }
scope { local { openAccount; repository account where (code == account.code) using records findAccount; } }
play Origin by ledger.Account { code = code; cash = cash; hold = hold; }
play Dest by ledger.Account { code = code; cash = cash; hold = hold; }
