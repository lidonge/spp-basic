domain snapscalar;
application scalarApp { environment testing { deploy snapscalar; transactions { mode: LOCAL; resource: scalarResource; } } }
tables entities { table ACCOUNT(Account) { primarykey(Account.code); } }
transactions { default at resource scalarResource; }
scope { local { openAccount; repository account where (code == account.code) using records findAccount; } }
