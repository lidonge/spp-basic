domain provider;
tables entities {
    table HANDOVERS(CustodyHandover) { primarykey(CustodyHandover.receiptNumber); }
    table TILLS(CustodyTill) { primarykey(CustodyTill.receiptNumber); }
}

scope { local { at resource(records) persist custodyHandover insert keys (receiptNumber) insertCustodyHandover; at resource(records) persist custodyTill insert keys (receiptNumber) insertCustodyTill; } }
quantumStore valuesStore { attribute CustodyHandover.cash; attribute CustodyTill.cash; }
