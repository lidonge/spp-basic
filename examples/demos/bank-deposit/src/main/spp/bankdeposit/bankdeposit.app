domain bankdeposit;

application bankDeposit {
    environment develop {
        deploy bankdeposit;
        transactions {
            mode: LOCAL;
            resource: cashRecordsResource;
            ordinaryUpdates: PARALLEL;
        }
    }
    environment testing {
        deploy bankdeposit;
        quantum {
            system: UNIFIED_STORE;
            resource: cashLedger;
        }
    }
}

requests {
    idempotency retention 3 days;
    duplicateWindow 5 seconds;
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
    table BANK_ACCOUNTS(BankAccount) {
        primarykey(BankAccount.accountNumber);
    }
}

tables roles {
    table INTEREST_SUBJECTS(InterestSubject) {
        primarykey(InterestSubject.accountNumber);
    }
    table COLLECTION_SUBJECTS(CollectionSubject) {
        primarykey(CollectionSubject.accountNumber);
    }
    table PRINCIPAL_SUBJECTS(PrincipalSubject) {
        primarykey(PrincipalSubject.accountNumber);
    }
    table INTEREST_INCOME_ACCOUNTS(InterestIncomeAccount) {
        primarykey(InterestIncomeAccount.accountNumber);
    }
    table COLLECTION_INCOME_ACCOUNTS(CollectionInterestIncomeAccount) {
        primarykey(CollectionInterestIncomeAccount.accountNumber);
    }
    table PRINCIPAL_RECOVERY_ACCOUNTS(PrincipalRecoveryAccount) {
        primarykey(PrincipalRecoveryAccount.accountNumber);
    }
    table CASH_REVERSAL_POSTINGS(CashReversalPostingLine) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        primarykey(CashReversalPostingLine.reversal, CashReversalPostingLine.slot);
        foreignkey(CashReversalPostingLine.reversal) references CashReversalAgreement;
    }
    table ACCOUNT_ACCRUAL(DepositAccrualState) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        primarykey(DepositAccrualState.accountNumber);
    }
    table CASH_POSTINGS(DepositPostingLine) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        primarykey(DepositPostingLine.deposit, DepositPostingLine.slot);
        foreignkey(DepositPostingLine.deposit) references CashDepositAgreement;
    }
    table DEPOSIT_ACCOUNTS(DepositAccount) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        primarykey(DepositAccount.accountNumber);
    }
    table CASH_SETTLEMENT_ACCOUNTS(CashSettlementAccount) {
        primarykey(CashSettlementAccount.accountNumber);
    }
    table ACCOUNT_ELIGIBILITY(AccountEligibility) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        primarykey(AccountEligibility.accountNumber);
    }
    table FEE_RATES(DepositFeeRate) {
        primarykey(DepositFeeRate.customerNumber, DepositFeeRate.tariff);
    }
    table CASH_FAILURES(CashFailureRecord) {
        primarykey(CashFailureRecord.handlingNumber);
        auto CashFailureRecord.handlingNumber prefix "FAILURE";
        snapshot(CashFailureRecord.deposit, CashFailureRecord.reversal);
    }
}

tables contracts {
    table CASH_DEPOSITS(CashDepositAgreement) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        snapshot(CashDepositAgreement.postingEvidence);
        primarykey(CashDepositAgreement.depositNumber);
        auto CashDepositAgreement.depositNumber prefix "DEPOSIT";
        foreignkey(CashDepositAgreement.account) references DepositAccount;
        foreignkey(CashDepositAgreement.settlement) references CashSettlementAccount;
        foreignkey(CashDepositAgreement.interestIncome) references InterestIncomeAccount;
        foreignkey(CashDepositAgreement.collectionIncome) references CollectionInterestIncomeAccount;
        foreignkey(CashDepositAgreement.principalRecovery) references PrincipalRecoveryAccount;
    }
    table CASH_REVERSALS(CashReversalAgreement) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        primarykey(CashReversalAgreement.reversalNumber);
        auto CashReversalAgreement.reversalNumber prefix "REVERSAL";
        foreignkey(CashReversalAgreement.original) references CashDepositAgreement;
    }
}

scope {
    local(in requestContext, out responseContext) {
        quantum resource(
            cashLedger,
            CashSettlementAccount.balance,
            DepositAccount.interestBase,
            DepositAccount.overdraftInterest,
            DepositAccount.collectionInterest,
            DepositAccount.overdraftPrincipal,
            InterestIncomeAccount.balance,
            CollectionInterestIncomeAccount.balance
        ) settleCashDeposit;
        quantum resource(
            cashLedger,
            CashSettlementAccount.balance,
            DepositAccount.interestBase,
            DepositAccount.overdraftInterest,
            DepositAccount.collectionInterest,
            DepositAccount.overdraftPrincipal,
            InterestIncomeAccount.balance,
            CollectionInterestIncomeAccount.balance
        ) reverseCashDeposit;
        quantum resource(
            cashLedger,
            CashSettlementAccount.balance,
            DepositAccount.interestBase,
            DepositAccount.overdraftInterest,
            DepositAccount.collectionInterest,
            DepositAccount.overdraftPrincipal,
            InterestIncomeAccount.balance,
            CollectionInterestIncomeAccount.balance
        ) originateClaims;
        duplicate key(
            DepositAccount.accountNumber,
            CashSettlementAccount.accountNumber
        ) facts(
            DepositRequest,
            CashChannel,
            DepositFeeParty,
            DepositFeeContext,
            AuthorizationEvidence,
            InterestIncomeAccount,
            CollectionInterestIncomeAccount,
            PrincipalRecoveryAccount
        ) window 5 seconds depositCash;
        duplicate key(
            DepositAccount.accountNumber,
            CashDepositAgreement.depositNumber
        ) facts(CashReversalAgreement) window 5 seconds reverseCash;
    }
}

web {
    expose openBankRepaymentAccounts;
    expose openDepositAccount;
    expose depositCash;
    expose reverseCash;
    expose previewCashReversal;
    expose readDepositAccount;
    expose readCashDeposit;
    expose readCashReversal;
}
