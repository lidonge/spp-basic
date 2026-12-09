import { expect } from "vitest";
import { at, bankCase, equalFact, type BankTest } from "./bank-test";
import { deposit, reversal } from "./inputs";

const crossBranch = (amount: number) => {
  const input = deposit(amount);
  return {
    ...input,
    depositFeeParty: {
      ...input.depositFeeParty,
      customerNumber: "FEE-CUSTOMER",
    },
    depositFeeContext: { ...input.depositFeeContext, branchNumber: "002" },
    depositOperatorFacts: { ...input.depositOperatorFacts, branch: "002" },
  };
};

async function registerTariff(bank: BankTest, discount: number) {
  await bank.call("registerFeeSchedule", {
    depositFeeRate: {
      customerNumber: "FEE-CUSTOMER",
      tariff: "TRF00001",
      rate: 0.001,
      discount,
      fixedAmount: 1,
      minimum: 2,
      maximum: 50,
    },
  });
}

async function noTrades(bank: BankTest) {
  expect(
    await bank.test.db.selectFrom("CASH_DEPOSITS").selectAll().execute(),
  ).toHaveLength(0);
  expect(
    await bank.test.db.selectFrom("CASH_POSTINGS").selectAll().execute(),
  ).toHaveLength(0);
}

bankCase(
  "preservesArchivedAccountControlChecksAndFrozenAmountCalculation",
  async (bank) => {
    const request = { depositRequest: { amount: 1 } };
    await bank.call("assessCashDeposit", {
      ...request,
      cashAccountControl: {
        controlStatus: "Normal",
        productKind: "DemandDeposit",
      },
      accountEligibility: { status: "ACTIVE" },
    });
    for (const [control, status, code] of [
      [{ controllingInstitution: "branch-1" }, "ACTIVE", "EN432"],
      [{ controlStatus: "PayNoReceive" }, "ACTIVE", "EN432"],
      [{ controlStatus: "Locked" }, "ACTIVE", "EN432"],
      [{}, "FROZEN", "EG877"],
      [{ cancelledOn: 20261007 }, "ACTIVE", "EN113"],
      [{ productKind: "RealEstate" }, "ACTIVE", "EI090"],
    ] as const) {
      await bank.reject(
        "assessCashDeposit",
        {
          ...request,
          cashAccountControl: control,
          accountEligibility: { status },
        },
        code,
      );
    }
    const plan = await bank.call("previewDeposit", {
      ...request,
      depositAccount: {
        interestBase: 10,
        frozenAmount: 10,
        loanState: "NORMAL",
      },
    });
    equalFact(at(plan, "depositPlan.newAvailableBalance"), 1);
  },
);

bankCase("missingFeeAndControlRejectionsLeaveNoMoneyOrTrade", async (bank) => {
  await bank.open();
  const input = crossBranch(600);
  await bank.reject(
    "quoteDepositFee",
    {
      depositRequest: input.depositRequest,
      depositFeeParty: input.depositFeeParty,
      depositFeeContext: input.depositFeeContext,
    },
    "DEPOSIT_FEE_RATE_NOT_FOUND",
  );
  await bank.reject("depositCash", input, "DEPOSIT_FEE_RATE_NOT_FOUND");
  await bank.reject(
    "depositCash",
    { ...deposit(600), cashAccountControl: { controlStatus: "Locked" } },
    "EN432",
  );
  const totals = await bank.balances();
  equalFact(at(totals, "depositAccount.interestBase"), 0);
  equalFact(at(totals, "cashSettlementAccount.balance"), 0);
  equalFact(at(totals, "accountEligibility.detailCount"), 0);
  await noTrades(bank);
});

bankCase("crossBranchMinimumFeeIsPersistedInBothFeeLines", async (bank) => {
  await bank.open();
  await registerTariff(bank, 1);
  const paid = await bank.call("depositCash", crossBranch(600));
  equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
  equalFact(at(paid, "cashDepositAgreement.fee"), 2);
  const stored = await bank.call("readCashDeposit", {
    cashDepositAgreement: {
      depositNumber: at(paid, "cashDepositAgreement.depositNumber"),
    },
  });
  const lines = at(stored, "depositPostingLines") as unknown[];
  expect(lines).toHaveLength(8);
  for (const line of lines)
    if ([7, 8].includes(Number(at(line, "slot"))))
      equalFact(at(line, "amount"), 2);
  equalFact(at(paid, "depositPostingTotals.debit"), 602);
  equalFact(at(paid, "depositPostingTotals.credit"), 602);
});

bankCase(
  "reversalPersistsEightInverseLinesIncludingOriginalCashFee",
  async (bank) => {
    await bank.open();
    await registerTariff(bank, 0.5);
    const paid = await bank.call("depositCash", crossBranch(10000));
    equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
    equalFact(at(paid, "cashDepositAgreement.fee"), 6);
    const reversed = await bank.call(
      "reverseCash",
      reversal(at(paid, "cashDepositAgreement.depositNumber"), 20261007),
    );
    equalFact(
      at(reversed, "cashReversalAgreement.resultInfo.status"),
      "SUCCEEDED",
    );
    equalFact(at(reversed, "cashReversalAgreement.refundAmount"), 6);
    const stored = await bank.call("readCashReversal", {
      cashReversalAgreement: {
        reversalNumber: at(reversed, "cashReversalAgreement.reversalNumber"),
      },
    });
    const lines = at(stored, "cashReversalPostingLines") as unknown[];
    expect(lines).toHaveLength(8);
    expect(new Set(lines.map((line) => at(line, "slot"))).size).toBe(8);
    for (const line of lines) {
      const slot = Number(at(line, "slot"));
      equalFact(at(line, "subject"), "DEMO-SUBJECT-" + slot);
      equalFact(
        at(line, "side"),
        [1, 2, 7].includes(slot) ? "Credit" : "Debit",
      );
      equalFact(
        at(line, "amount"),
        [1, 3].includes(slot) ? 10000 : [7, 8].includes(slot) ? 6 : 0,
      );
    }
    equalFact(at(reversed, "depositAccount.interestBase"), 0);
    equalFact(at(reversed, "accountEligibility.accountBalance"), 0);
  },
);

bankCase("branchAndOperatorRejectionsLeaveNoTradeOrMoney", async (bank) => {
  await bank.open();
  const input = deposit(100);
  const restricted = {
    ...input,
    depositBankProfile: {
      ...input.depositBankProfile,
      depositRange: "SameBranch",
      openingBranch: "002",
    },
    depositOperatorFacts: {
      ...input.depositOperatorFacts,
      accountingCentre: false,
    },
  };
  await bank.reject("depositCash", restricted, "EN134");
  await bank.reject(
    "depositCash",
    {
      ...restricted,
      depositOperatorFacts: {
        ...restricted.depositOperatorFacts,
        area: "R002",
      },
    },
    "DEPOSIT_OPERATOR_CONTEXT_MISMATCH",
  );
  const saved = await bank.balances();
  equalFact(at(saved, "depositAccount.interestBase"), 0);
  equalFact(at(saved, "cashSettlementAccount.balance"), 0);
  equalFact(at(saved, "accountEligibility.detailCount"), 0);
  for (const table of ["CASH_DEPOSITS", "CASH_POSTINGS"] as const) {
    expect(
      await bank.test.db.selectFrom(table).selectAll().execute(),
    ).toHaveLength(0);
  }
});

bankCase(
  "completedDepositRetainsWarningsAndOriginalOperatorFacts",
  async (bank) => {
    await bank.open();
    const input = deposit(600);
    const paid = await bank.call("depositCash", {
      ...input,
      depositBankProfile: {
        ...input.depositBankProfile,
        accountSeries: "49927",
        cardLinked: true,
        cardRecordFound: true,
        cardLoss: "Oral",
        passbookLoss: "Written",
      },
      depositOperatorFacts: {
        ...input.depositOperatorFacts,
        numericTeller: true,
        mode: "Online",
        agencySigned: false,
      },
      cashChannel: { ...input.cashChannel, businessCode: "SA0" },
      cashAuthorizationPolicy: {
        ...input.cashAuthorizationPolicy,
        warningThreshold: 500,
      },
    });
    equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
    const receipt = {
      cashDepositAgreement: {
        depositNumber: at(paid, "cashDepositAgreement.depositNumber"),
      },
    };
    const saved = await bank.call("readCashDeposit", receipt);
    for (const [field, expected] of Object.entries({
      "notices.cardWarning": "WN200",
      "notices.passbookWarning": "WN201",
      "admission.status": "WARNING",
      "admission.warningCode": "F0554",
      "operator.transactionPrefix": "SA01102",
      "operator.agencySigned": false,
      "bankProfile.accountSeries": "49927",
    }))
      equalFact(at(saved, "cashDepositAgreement." + field), expected);
    await bank.call("depositCash", {
      ...input,
      depositOperatorFacts: {
        ...input.depositOperatorFacts,
        agencySigned: true,
      },
    });
    const reread = await bank.call("readCashDeposit", receipt);
    for (const field of ["notices", "operator", "bankProfile"]) {
      equalFact(
        at(reread, "cashDepositAgreement." + field),
        at(saved, "cashDepositAgreement." + field),
      );
    }
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 1200);
  },
);
