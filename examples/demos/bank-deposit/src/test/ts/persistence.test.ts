import { expect } from "vitest";
import { at, bankCase, equalFact } from "./bank-test";
import {
  accountInputs,
  deposit,
  opening,
  repaymentAccounts,
  reversal,
} from "./inputs";

bankCase("zeroOpeningThenCashDepositAndSameDayReversal", async (bank) => {
  await bank.open();
  equalFact(at(await bank.balances(), "depositAccount.interestBase"), 0);

  const paid = await bank.call("depositCash", deposit(100));
  expect(at(paid, "cashDepositAgreement.resultInfo.status")).toBe("SUCCEEDED");
  const number = at(paid, "cashDepositAgreement.depositNumber");
  expect(number).toEqual(expect.any(String));

  const afterDeposit = await bank.balances();
  equalFact(at(afterDeposit, "depositAccount.interestBase"), 100);
  equalFact(at(afterDeposit, "cashSettlementAccount.balance"), -100);

  const reversed = await bank.call("reverseCash", reversal(number, 20261007));
  expect(at(reversed, "cashReversalAgreement.resultInfo.status")).toBe(
    "SUCCEEDED",
  );
  const afterReversal = await bank.balances();
  equalFact(at(afterReversal, "depositAccount.interestBase"), 0);
  equalFact(at(afterReversal, "cashSettlementAccount.balance"), 0);
});

const depositNumber = (result: unknown) =>
  at(result, "cashDepositAgreement.depositNumber");
const readOriginal = (bank: import("./bank-test").BankTest, number: unknown) =>
  bank.call("readCashDeposit", {
    cashDepositAgreement: { depositNumber: number },
  });

bankCase("crossDayReversalPreservesLaterDeposit", async (bank) => {
  await bank.open();
  const first = await bank.call("depositCash", deposit(100));
  await bank.call("depositCash", deposit(50));
  const reversed = await bank.call(
    "reverseCash",
    reversal(depositNumber(first), 20261008),
  );
  expect(at(reversed, "cashReversalAgreement.resultInfo.status")).toBe(
    "SUCCEEDED",
  );
  equalFact(at(reversed, "depositAccount.interestBase"), 50);
  equalFact(at(reversed, "cashSettlementAccount.balance"), -50);
  equalFact(
    at(reversed, "cashReversalAgreement.reverseInstitutionLimit"),
    false,
  );
  equalFact(at(reversed, "accountEligibility.lastTransactionDate"), 20261008);
});

bankCase(
  "previewsCurrentFactsWithoutCommittingAndAllowsLaterReversal",
  async (bank) => {
    await bank.open();
    const paid = await bank.call("depositCash", deposit(100));
    await bank.call("depositCash", deposit(5));
    const input = reversal(depositNumber(paid), 20261007);
    const preview = await bank.call("previewCashReversal", input);
    expect(at(preview, "cashReversalPostingLines")).toHaveLength(8);
    equalFact(at(preview, "depositPostingTotals.debit"), 100);
    equalFact(at(preview, "depositPostingTotals.credit"), 100);
    equalFact(at(preview, "depositAccount.interestBase"), 105);
    equalFact(at(preview, "cashDepositAgreement.reversed"), false);
    equalFact(
      at(
        await readOriginal(bank, depositNumber(paid)),
        "cashDepositAgreement.reversed",
      ),
      false,
    );
    expect(
      await bank.test.db.selectFrom("CASH_REVERSALS").selectAll().execute(),
    ).toHaveLength(0);
    expect(
      await bank.test.db
        .selectFrom("CASH_REVERSAL_POSTINGS")
        .selectAll()
        .execute(),
    ).toHaveLength(0);
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 105);
    await bank.call("reverseCash", input);
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 5);
  },
);

bankCase("missingOriginalRejectsPreviewWithoutWrites", async (bank) => {
  await bank.open();
  const paid = await bank.call("depositCash", deposit(100));
  await bank.reject(
    "previewCashReversal",
    reversal("MISSING", 20261007),
    "PARTICIPANT_NOT_IDENTIFIED",
  );
  equalFact(
    at(
      await readOriginal(bank, depositNumber(paid)),
      "cashDepositAgreement.reversed",
    ),
    false,
  );
  expect(
    await bank.test.db.selectFrom("CASH_REVERSALS").selectAll().execute(),
  ).toHaveLength(0);
  expect(
    await bank.test.db
      .selectFrom("CASH_REVERSAL_POSTINGS")
      .selectAll()
      .execute(),
  ).toHaveLength(0);
  equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
});

bankCase(
  "storedDailyTotalsTriggerWarningAndResetOnNextBusinessDay",
  async (bank) => {
    await bank.open();
    for (const [amount, date, balance, daily, count, warning] of [
      [300, 20261007, 300, 300, 1, ""],
      [300, 20261007, 600, 600, 2, "F0554"],
      [100, 20261008, 700, 100, 3, ""],
    ] as const) {
      const input = deposit(amount);
      const result = await bank.call("depositCash", {
        ...input,
        businessDay: { date },
        depositRequest: { amount, currency: "CNY", valueDate: date },
        cashAuthorizationPolicy: { warningThreshold: 500, tellerLimit: 100000 },
        cashChannel: { ...input.cashChannel, businessCode: "SA0" },
      });
      const stored = await bank.balances();
      equalFact(at(stored, "accountEligibility.cashDepositedToday"), daily);
      equalFact(at(stored, "accountEligibility.detailCount"), count);
      equalFact(at(stored, "accountEligibility.lastTransactionDate"), date);
      equalFact(at(stored, "accountEligibility.transferredToday"), 0);
      equalFact(at(stored, "depositAccount.interestBase"), balance);
      const original = await readOriginal(bank, depositNumber(result));
      equalFact(
        at(original, "cashDepositAgreement.admission.warningCode"),
        warning,
      );
      equalFact(
        at(original, "cashDepositAgreement.admission.dayCashTotal"),
        daily,
      );
    }
    equalFact(
      at(await bank.balances(), "depositAccrualState.normalProduct"),
      600,
    );
  },
);

bankCase("invalidAccrualUnitRejectsBeforeAnyTradeOrMoney", async (bank) => {
  await bank.open();
  const input = deposit(100);
  await bank.reject(
    "depositCash",
    {
      ...input,
      depositInterestPolicy: { ...input.depositInterestPolicy, normalUnit: 0 },
    },
    "INVALID_ACCRUAL_UNIT",
  );
  const account = await bank.balances();
  equalFact(at(account, "depositAccount.interestBase"), 0);
  equalFact(at(account, "depositAccrualState.normalProduct"), 0);
  equalFact(at(account, "depositAccrualState.lastProductDate"), 20261007);
  expect(
    await bank.test.db.selectFrom("CASH_DEPOSITS").selectAll().execute(),
  ).toHaveLength(0);
  expect(
    await bank.test.db.selectFrom("CASH_POSTINGS").selectAll().execute(),
  ).toHaveLength(0);
});

for (const [name, change, code] of [
  [
    "missingOriginalIsNotTreatedAsACommittedDeposit",
    "missing",
    "PARTICIPANT_NOT_IDENTIFIED",
  ],
  [
    "storedUnbalancedOriginalIsRejectedBeforeReversal",
    "amount",
    "ORIGINAL_DEPOSIT_MOVEMENT_NOT_BALANCED",
  ],
  [
    "storedOriginalAccountChangeIsRejectedBeforeReversal",
    "account",
    "ORIGINAL_DEPOSIT_ACCOUNT_MISMATCH",
  ],
] as const) {
  bankCase(name, async (bank) => {
    await bank.open();
    await bank.call("openDepositAccount", opening("ACCOUNT-002", "CASH-002"));
    const paid = await bank.call("depositCash", deposit(100));
    const number = String(depositNumber(paid));
    if (change !== "missing") {
      const update = await bank.test.db
        .updateTable("CASH_DEPOSITS")
        .set(
          change === "amount"
            ? { AMOUNT: "999" }
            : { ACCOUNT_ACCOUNTNUMBER: "ACCOUNT-002" },
        )
        .where("DEPOSITNUMBER", "=", number)
        .executeTakeFirst();
      expect(update.numUpdatedRows).toBe(1n);
    }
    await bank.reject(
      "reverseCash",
      reversal(change === "missing" ? "NONEXISTENT" : number, 20261007),
      code,
    );
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
    equalFact(at(await bank.balances(), "cashSettlementAccount.balance"), -100);
    equalFact(
      at(
        await bank.call(
          "readDepositAccount",
          accountInputs("ACCOUNT-002", "CASH-002"),
        ),
        "depositAccount.interestBase",
      ),
      0,
    );
    expect(
      await bank.test.db.selectFrom("CASH_REVERSALS").selectAll().execute(),
    ).toHaveLength(0);
    expect(
      await bank.test.db
        .selectFrom("CASH_REVERSAL_POSTINGS")
        .selectAll()
        .execute(),
    ).toHaveLength(0);
  });
}

for (const [name, change, code] of [
  [
    "changedOriginalPostingAmountPreventsReversal",
    "amount",
    "ORIGINAL_DEPOSIT_LEDGER_EVIDENCE_MISMATCH",
  ],
  [
    "missingOriginalPostingPreventsReversal",
    "missing",
    "INVALID_ORIGINAL_DEPOSIT_POSTINGS",
  ],
  [
    "changedOriginalPostingSubjectPreventsReversal",
    "subject",
    "ORIGINAL_DEPOSIT_LEDGER_EVIDENCE_MISMATCH",
  ],
] as const) {
  bankCase(name, async (bank) => {
    await bank.open();
    const number = String(
      depositNumber(await bank.call("depositCash", deposit(100))),
    );
    const db = bank.test.db;
    if (change === "missing") {
      const deleted = await db
        .deleteFrom("CASH_POSTINGS")
        .where("SLOT", "=", 1)
        .executeTakeFirst();
      expect(deleted.numDeletedRows).toBe(1n);
    } else {
      const edited = await db
        .updateTable("CASH_POSTINGS")
        .set(
          change === "amount"
            ? { AMOUNT: "999" }
            : { SUBJECT: "WRONG_SUBJECT" },
        )
        .where("SLOT", "=", 1)
        .executeTakeFirst();
      expect(edited.numUpdatedRows).toBe(1n);
    }
    expect(
      at(await readOriginal(bank, number), "depositPostingLines"),
    ).toHaveLength(change === "missing" ? 7 : 8);
    await bank.reject("reverseCash", reversal(number, 20261007), code);
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
    equalFact(at(await bank.balances(), "cashSettlementAccount.balance"), -100);
    equalFact(
      at(await readOriginal(bank, number), "cashDepositAgreement.reversed"),
      false,
    );
    expect(
      await db.selectFrom("CASH_REVERSAL_POSTINGS").selectAll().execute(),
    ).toHaveLength(0);
  });
}

bankCase(
  "currentFrozenStatusOverridesCallerAndOriginalActiveFacts",
  async (bank) => {
    await bank.open();
    const number = String(
      depositNumber(await bank.call("depositCash", deposit(100))),
    );
    const update = await bank.test.db
      .updateTable("ACCOUNT_ELIGIBILITY")
      .set({ STATUS: "FROZEN" })
      .where("ACCOUNTNUMBER", "=", "ACCOUNT-001")
      .executeTakeFirst();
    expect(update.numUpdatedRows).toBe(1n);
    const input = {
      ...reversal(number, 20261007),
      accountEligibility: { accountNumber: "ACCOUNT-001", status: "ACTIVE" },
    };
    await bank.reject("reverseCash", input, "EN111");
    await bank.reject(
      "reverseCash",
      {
        ...input,
        depositOperatorFacts: {
          ...input.depositOperatorFacts,
          transactionPrefix: "SA01116",
        },
      },
      "UNSUPPORTED_CASH_REVERSAL_PATH",
    );
    const stored = await bank.balances();
    equalFact(at(stored, "depositAccount.interestBase"), 100);
    equalFact(at(stored, "accountEligibility.status"), "FROZEN");
    equalFact(
      at(await readOriginal(bank, number), "cashDepositAgreement.reversed"),
      false,
    );
    expect(
      await bank.test.db.selectFrom("CASH_REVERSALS").selectAll().execute(),
    ).toHaveLength(0);
  },
);

bankCase("depositQueriesReplaceForgedAccountAndComputedFacts", async (bank) => {
  await bank.open();
  const result = await bank.call("depositCash", {
    ...deposit(100),
    depositAccount: {
      accountNumber: "ACCOUNT-001",
      interestBase: 999,
      overdraftInterest: 888,
      overdraftPrincipal: 777,
    },
    accountEligibility: {
      accountNumber: "ACCOUNT-001",
      status: "CLOSED",
      detailCount: 999,
      accountBalance: 999,
    },
    cashSettlementAccount: { accountNumber: "CASH-001", balance: 999 },
    depositPlan: { interestBaseIncrease: 999, principalPaid: 888 },
    cashDepositAgreement: {
      amount: 999,
      interestBaseDelta: 999,
      interestPaid: 888,
    },
  });
  equalFact(at(result, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
  equalFact(at(result, "cashDepositAgreement.amount"), 100);
  equalFact(at(result, "cashDepositAgreement.interestBaseDelta"), 100);
  equalFact(at(result, "cashDepositAgreement.interestPaid"), 0);
  equalFact(at(result, "accountEligibility.detailCount"), 1);
  equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
  equalFact(at(await bank.balances(), "cashSettlementAccount.balance"), -100);
});

bankCase("reversalQueriesReplaceForgedOriginalAmount", async (bank) => {
  await bank.open();
  const number = depositNumber(await bank.call("depositCash", deposit(100)));
  const result = await bank.call("reverseCash", {
    ...reversal(number, 20261007),
    cashDepositAgreement: {
      depositNumber: number,
      amount: 999,
      interestBaseDelta: 999,
      reversed: true,
    },
  });
  equalFact(at(result, "cashReversalAgreement.resultInfo.status"), "SUCCEEDED");
  equalFact(at(result, "cashDepositAgreement.amount"), 100);
  equalFact(at(result, "depositAccount.interestBase"), 0);
  equalFact(at(result, "cashSettlementAccount.balance"), 0);
});

bankCase("reversalRejectsEveryChangedSettlementParticipant", async (bank) => {
  await bank.open();
  await bank.call("openDepositAccount", opening("ACCOUNT-002", "CASH-002"));
  await bank.call("openBankRepaymentAccounts", {
    interestSubject: { accountNumber: "OTHER-INTEREST" },
    collectionSubject: { accountNumber: "OTHER-COLLECTION" },
    principalSubject: { accountNumber: "OTHER-PRINCIPAL" },
  });
  const number = depositNumber(await bank.call("depositCash", deposit(100)));
  for (const [role, accountNumber] of Object.entries({
    cashSettlementAccount: "CASH-002",
    interestIncomeAccount: "OTHER-INTEREST",
    collectionInterestIncomeAccount: "OTHER-COLLECTION",
    principalRecoveryAccount: "OTHER-PRINCIPAL",
  })) {
    await bank.reject(
      "reverseCash",
      { ...reversal(number, 20261007), [role]: { accountNumber } },
      "ORIGINAL_SETTLEMENT_ACCOUNTS_MISMATCH",
    );
    equalFact(
      at(await readOriginal(bank, number), "cashDepositAgreement.reversed"),
      false,
    );
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
    const other = await bank.call("readDepositAccount", {
      ...accountInputs(),
      [role]: { accountNumber },
    });
    equalFact(at(other, role + ".balance"), 0);
  }
});

bankCase(
  "openingWithLimitedFactsGetsBusinessDefaultsFromSource",
  async (bank) => {
    await bank.call("openBankRepaymentAccounts", repaymentAccounts);
    await bank
      .prepare("openDepositAccount", {
        bankAccount: { accountNumber: "ACCOUNT-001" },
        depositAccount: {},
        accountEligibility: { openedOn: 20261007 },
        cashSettlementAccount: { accountNumber: "CASH-001" },
        depositAccrualState: {},
        accountOpeningAgreement: {},
      })
      .execute();
    const saved = await bank.balances();
    equalFact(at(saved, "depositAccount.loanState"), "NORMAL");
    equalFact(at(saved, "depositAccount.interestBase"), 0);
    equalFact(at(saved, "accountEligibility.status"), "ACTIVE");
    equalFact(at(saved, "accountEligibility.lastTransactionDate"), 20261007);
    equalFact(at(saved, "depositAccrualState.normalProduct"), 0);
    const paid = await bank.call("depositCash", deposit(100));
    equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
    equalFact(at(paid, "depositAccount.interestBase"), 100);
  },
);

bankCase("nextDayDepositAccruesPriorBalanceAndPersistsIt", async (bank) => {
  await bank.open();
  const paid = await bank.call("depositCash", deposit(100));
  const second = await bank.call("depositCash", {
    ...deposit(50),
    businessDay: { date: 20261008 },
    depositRequest: { amount: 50, currency: "CNY", valueDate: 20261008 },
  });
  equalFact(at(second, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
  equalFact(at(second, "depositAccrualPlan.normalDays"), 1);
  equalFact(at(second, "depositAccrualPlan.normalIncrement"), 100);
  const stored = await bank.balances();
  equalFact(at(stored, "depositAccrualState.normalProduct"), 100);
  equalFact(at(stored, "depositAccrualState.lastProductDate"), 20261008);
  const reversed = await bank.call(
    "reverseCash",
    reversal(depositNumber(paid), 20261008),
  );
  equalFact(
    at(reversed, "cashReversalAgreement.resultInfo.status"),
    "SUCCEEDED",
  );
  equalFact(at(reversed, "depositAccount.interestBase"), 50);
  equalFact(at(reversed, "depositAccrualState.normalProduct"), 100);
});

bankCase(
  "agreementWindowAndFiveBandsAccrueThroughStoredDepositScenario",
  async (bank) => {
    await bank.open();
    await bank.call("depositCash", deposit(650));
    const paid = await bank.call("depositCash", {
      ...deposit(50),
      businessDay: { date: 20261017 },
      depositRequest: { amount: 50, currency: "CNY", valueDate: 20261017 },
      agreementTerm: { effectiveDate: 20261013, cancelDate: 0 },
      agreementPolicy: { enabled: true, mode: "2", currency: "CNY" },
      agreementBands: [5, 4, 3, 2, 1].map((slot) => ({
        slot,
        threshold: slot * 100,
      })),
    });
    equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
    equalFact(at(paid, "depositAccrualPlan.normalDays"), 10);
    equalFact(at(paid, "depositAccrualPlan.normalIncrement"), 4300);
    equalFact(at(paid, "depositAccrualPlan.agreementIncrement"), 2200);
    const stored = await bank.balances();
    equalFact(at(stored, "depositAccrualState.normalProduct"), 4300);
    equalFact(at(stored, "depositAccrualState.agreementProduct"), 2200);
    equalFact(at(paid, "depositAccount.interestBase"), 700);
  },
);

bankCase("depositRejectsFactsFromAnotherAccountBeforePosting", async (bank) => {
  await bank.open();
  await bank.call("openDepositAccount", opening("ACCOUNT-002", "CASH-002"));
  await bank.reject(
    "depositCash",
    { ...deposit(100), accountEligibility: { accountNumber: "ACCOUNT-002" } },
    "ACCOUNT_PARTICIPANTS_MISMATCH",
  );
  equalFact(at(await bank.balances(), "depositAccount.interestBase"), 0);
});

bankCase("reversalRejectsAnotherAccountsOriginalReceipt", async (bank) => {
  await bank.open();
  await bank.call("openDepositAccount", opening("ACCOUNT-002", "CASH-002"));
  const number = depositNumber(await bank.call("depositCash", deposit(100)));
  const other = accountInputs("ACCOUNT-002");
  await bank.reject(
    "reverseCash",
    {
      ...reversal(number, 20261007),
      depositAccount: other.depositAccount,
      accountEligibility: other.accountEligibility,
      depositAccrualState: other.depositAccrualState,
    },
    "ORIGINAL_DEPOSIT_ACCOUNT_MISMATCH",
  );
  equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
});

bankCase("overnightMode2UsesProcessingDayForRestoredMetadata", async (bank) => {
  await bank.open();
  const number = depositNumber(await bank.call("depositCash", deposit(100)));
  const result = await bank.call(
    "reverseCash",
    reversal(number, 20261008, true),
  );
  equalFact(at(result, "cashReversalAgreement.resultInfo.status"), "SUCCEEDED");
  equalFact(at(result, "accountEligibility.lastTransactionDate"), 20261008);
  equalFact(at(result, "cashReversalAgreement.reverseInstitutionLimit"), false);
});
