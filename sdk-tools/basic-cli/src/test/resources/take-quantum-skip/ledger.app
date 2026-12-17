domain ledger;
application basicLedger { environment develop { deploy ledger; transactions { mode: LOCAL; resource: ledgerResource; } } }
tables entities { table ACCOUNT(Account) { primarykey(Account.code); } }
transactions { default at resource ledgerResource; }
play Origin by ledger.Account { code = code; cash = cash; }
play Dest by ledger.Account { code = code; cash = cash; }
play Extra by ledger.Account { code = code; cash = cash; }
scope { local { quantum resource(ledgerResource, Account.cash) move; } }
