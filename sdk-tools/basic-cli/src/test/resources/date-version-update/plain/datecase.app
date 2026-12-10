domain datecase;

application dateApp { environment testing { deploy datecase; } }

tables entities {
    table ACCOUNT(Account) {
        primarykey(Account.accountId);
    }
}

scope {
    local { openAccount; changeStage; }
}
