const account = (accountNumber: string) => ({ accountNumber });
const interestIncomeAccount = account("BANK-INTEREST");
const collectionInterestIncomeAccount = account("BANK-COLLECTION");
const principalRecoveryAccount = account("BANK-PRINCIPAL");

export const accountInputs = (
  owner = "ACCOUNT-001",
  settlement = "CASH-001",
) => ({
  depositAccount: account(owner),
  accountEligibility: account(owner),
  cashSettlementAccount: account(settlement),
  interestIncomeAccount,
  collectionInterestIncomeAccount,
  principalRecoveryAccount,
  depositAccrualState: account(owner),
});

export const repaymentAccounts = {
  interestSubject: interestIncomeAccount,
  collectionSubject: collectionInterestIncomeAccount,
  principalSubject: principalRecoveryAccount,
};

export const opening = (owner = "ACCOUNT-001", settlement = "CASH-001") => ({
  bankAccount: account(owner),
  depositAccount: { loanState: "NORMAL" },
  accountEligibility: { status: "ACTIVE", openedOn: 20261007 },
  cashSettlementAccount: account(settlement),
});

export const postingLines = () =>
  Array.from({ length: 8 }, (_, index) => ({
    slot: index + 1,
    subject: "DEMO-SUBJECT-" + (index + 1),
    side: [0, 1, 6].includes(index) ? "Debit" : "Credit",
  }));

export const deposit = (amount: number) => ({
  ...accountInputs(),
  depositRequest: { amount, currency: "USD", valueDate: 20261007 },
  businessDay: { date: 20261007 },
  depositInterestPolicy: {
    normalEnabled: true,
    normalUnit: 1,
    overdraftUnit: 1,
  },
  interestCalendar: { convention: "ACT" },
  agreementPolicy: { enabled: false, mode: "2", currency: "USD" },
  agreementBands: Array.from({ length: 5 }, (_, index) => ({
    slot: 5 - index,
    threshold: 0,
  })),
  depositDetailPolicy: { itemCount: 1 },
  cashChannel: { teller: true, channel: "Teller", transactionId: "DEP_CASH" },
  cashAuthorizationPolicy: { tellerLimit: 100000 },
  depositFeeParty: {
    accountKind: "NormalSavings",
    branchNumber: "001",
    regionCode: "R001",
  },
  depositFeeContext: {
    channel: "Teller",
    branchNumber: "001",
    regionCode: "R001",
  },
  depositOperatorFacts: {
    branch: "001",
    area: "R001",
    province: "P1",
    accountingCentre: true,
    operationCode: "1102",
    transactionPrefix: "SA01102",
  },
  depositBankProfile: {
    normalSavings: true,
    depositRange: "All",
    openingProvince: "P1",
  },
  depositPostingLines: postingLines(),
});

export const reversal = (
  depositNumber: unknown,
  businessDate: number,
  overnightMode2 = false,
) => ({
  ...accountInputs(),
  cashDepositAgreement: { depositNumber },
  cashReversalAgreement: { businessDate, newDetailItems: 1, overnightMode2 },
  cashChannel: { teller: true, channel: "Teller", transactionId: "DEP_CASH" },
  depositOperatorFacts: { operationCode: "1102", transactionPrefix: "SA01102" },
});
