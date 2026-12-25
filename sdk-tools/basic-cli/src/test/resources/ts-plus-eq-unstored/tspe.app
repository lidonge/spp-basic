domain tspe;
application tspeApp { environment testing { deploy tspe; transactions { mode: LOCAL; resource: tspeDb; } } }
transactions { default at resource tspeDb; }
tables entities { table ACCOUNTS(Account) { primarykey(Account.code); } table VAULTS(Vault) { primarykey(Vault.code); } }
scope { local { repository vault where (code == request.vault) readVault;
    optional repository account where (code == request.code) readAccount; number(Tag.ref, "T") stamp;
    addToUnstored; addAfterInsert; addToStored; removeFromUnstored; numberToUnstored; failThenAdd; addAfterRead; addAfterReadAccount; dropStored; showAccount; showVault; seed; seedAccount; } }
