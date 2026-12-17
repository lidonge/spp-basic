domain snaploop;
application loopApp { environment testing { deploy snaploop; transactions { mode: LOCAL; resource: loopResource; } } }
tables entities { table ACCOUNT(Account) { primarykey(Account.code); } }
transactions { default at resource loopResource; }
scope { local { openAccount; repository account where (code == account.code) using records findAccount; } }
