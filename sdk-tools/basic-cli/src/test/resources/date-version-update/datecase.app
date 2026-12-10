domain datecase;

application dateApp { environment testing { deploy datecase; } }

tables entities {
    table ACCOUNT(Account) {
        primarykey(Account.accountId);
    }
    table POOL(Pool) {
        primarykey(Pool.poolId);
    }
}

scope {
    local { openAccount; changeStage; }
}
