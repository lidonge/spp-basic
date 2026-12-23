domain purse;
application purseApp { environment testing { deploy purse; transactions { mode: LOCAL; resource: purseResource; } } }
tables entities {
    table WALLET(Wallet) { primarykey(Wallet.code); }
    table SINK(Sink) { primarykey(Sink.code); }
}
transactions { default at resource purseResource; }
scope { local {
    optional repository wallet where (code == wallet.code) readWallet;
    optional repository sink where (code == sink.code) readSink;
} }
technical services { bumper; confirmations; }
intercept updateSink { before: bumper; }
intercept pickMember { before: confirmations; after: confirmations; }
intercept pickBadge { before: confirmations; after: confirmations; }
intercept dropHeld { after: confirmations; }
