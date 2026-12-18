domain walletdemo;
application walletDemo {
    environment develop {
        deploy walletdemo;
        transactions { mode: LOCAL; resource: walletResource; }
    }
}
tables entities {
    table FUNDING(Funding) { primarykey(Funding.code); }
    table WALLET(Wallet) { primarykey(Wallet.code); }
    table RECEIPT(Receipt) { primarykey(Receipt.code); }
}
quantumStore localValues {
    attribute Funding.cash;
    attribute Wallet.balance;
}
transactions { default at resource walletResource; }
scope { local {
    repository wallet where (code == wallet.code) using records findWallet;
    insertReceipt;
    moveTopUp;
} }
