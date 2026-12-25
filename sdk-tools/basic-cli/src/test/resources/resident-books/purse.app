domain purse;
application purseApp { environment residentprobe { deploy purse; transactions { mode: SAGA; resource: purseResource; } quantum { system: UNIFIED_SERVICE; resource: positions; } } }
bind Wallet.holds implementation "spp.lib.LinkedOrderedQueue" { };
tables entities { table WALLET(Wallet) { primarykey(Wallet.code); } }
transactions { default at resource purseResource; }
scope { local { takeHold; dropHold; openWallet; } }
