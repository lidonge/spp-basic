domain bankdeposit;

technical services {
    invocationTrace;
}

intercept scenarios {
    before: invocationTrace;
    after: invocationTrace;
    failure: invocationTrace;
}

intercept prepareDepositAgreement, prepareCashReversalPostings, insertCashDepositAgreement, insertCashReversalAgreement {
    before: invocationTrace;
    after: invocationTrace;
    failure: invocationTrace;
}
