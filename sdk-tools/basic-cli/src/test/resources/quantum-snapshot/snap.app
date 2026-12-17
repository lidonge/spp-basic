domain snap;
application snapApp { environment testing { deploy snap; transactions { mode: LOCAL; resource: snapResource; } } }
tables entities { table ACCOUNT(Account) { primarykey(Account.code); } }
transactions { default at resource snapResource; }
scope { local { openAccount; repository account where (code == account.code) using records findAccount; } }
play Origin by snap.Account { code = code; cash = cash; hold = hold; }
play Dest by snap.Account { code = code; cash = cash; hold = hold; }
play Third by snap.Account { code = code; cash = cash; hold = hold; }
