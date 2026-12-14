domain ledger;

application basicLedger {
    environment develop {
        deploy ledger;
        deploy positions;
        deploy reserves;
        transactions {
            mode: LOCAL;
            resource: ledgerResource;
        }
    }
}

tables entities {
    table LEDGER_ENTRIES(Entry) {
        primarykey(Entry.code);
    }
}

transactions {
    default at resource ledgerResource;
}

scope {
    local {
        repository entry where (code == entry.code) using records findEntry;
        moveFunds;
        settleFunds;
        movePosition;
        moveWallet;
    }
}

technical services {
    callCounter;
    entryPrimary;
    feeReplicas;
}

intercept services {
    before: callCounter;
    after: callCounter;
    failure: callCounter;
}

intercept findEntry {
    before: entryPrimary;
}

intercept findFee {
    before: feeReplicas;
}
