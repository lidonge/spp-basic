domain netting;
application settlementDemo {
    environment develop {
        deploy netting;
        transactions { mode: LOCAL; resource: demoDatabase; }
    }
}
requests {
    idempotency retention 1 day;
    duplicateWindow 30 seconds;
}
header requestContext {
    unique String globalSerialNumber;
    String callerId;
    String requestSerialNumber;
    String callMode;
    String callOrigin;
}
header responseContext {
    String status(Default = "OK");
}
tables entities {
    table LEDGER_ACCOUNTS(LedgerAccount) {
        primarykey(LedgerAccount.accountCode);
    }
}
scope {
    local(in requestContext, out responseContext) {
        settleSplit;
        duplicate key(Payment.reference) facts(Source.accountCode, Transit.accountCode, Destination.accountCode, Payment.amount) payThroughTransit;
    }
}
web { expose payThroughTransit; }
quantumStore localValues {
    attribute LedgerAccount.balance;
}
