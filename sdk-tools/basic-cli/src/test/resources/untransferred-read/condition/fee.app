domain fee;
application feeApp { environment develop { deploy fee; transactions { mode: LOCAL; resource: feeResource; } } }
tables entities {
    table WALLET(Wallet) { primarykey(Wallet.code); }
    table SINK(Sink) { primarykey(Sink.code); }
    table CHARGE(Charge) { primarykey(Charge.code); }
}
transactions { default at resource feeResource; }
scope { local {
    optional repository wallet where (code == wallet.code) readWallet;
    optional repository sink where (code == sink.code) readSink;
    optional repository charge where (code == charge.code) readCharge;
} }
