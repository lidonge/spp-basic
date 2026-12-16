domain split;

application splitApp {
    environment develop {
        deploy split;
        transactions { mode: LOCAL; resource: ledgerResource; }
    }
}
transactions { default at resource ledgerResource; }

tables entities {
    table LEDGER_ENTRIES(Entry) { primarykey(Entry.code); }
    table DEPOSITS(Deposit) { primarykey(Deposit.code); }
}
scope {
    local {
        quantum resource(depositResource, Deposit.free, Deposit.held) holdDeposit;
        quantum resource(ledgerResource, Entry.balance) moveEntry;
    }
}
