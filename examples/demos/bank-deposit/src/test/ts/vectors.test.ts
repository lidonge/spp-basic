import { expect } from "vitest";
import { defaultFixture } from "./fixture-defaults";
import { at, bankCase, equalFact, type Facts, vectors } from "./bank-test";

type RuleVector = {
  service: string;
  input: Facts;
  code?: string;
  expected?: Facts;
};

for (const [name, file, size, root] of [
  [
    "recordedBankQualificationAndDocumentNotices",
    "bank-qualification-cases.json",
    54,
    "depositNotices",
  ],
  [
    "recordedAdmissionAndAuthorizationRules",
    "admission-cases.json",
    49,
    "admissionDecision",
  ],
  ["recordedFeeRoundingAndTariffRules", "fee-cases.json", 16, "depositFeePlan"],
] as const) {
  bankCase(name, async (bank) => {
    for (const row of await vectors<RuleVector>(file, size)) {
      if (row.code) {
        await bank.reject(row.service, row.input, row.code);
      } else {
        const result = await bank.call(row.service, row.input);
        for (const [field, value] of Object.entries(row.expected ?? {}))
          if (value !== null) equalFact(at(result, root + "." + field), value);
      }
    }
  });
}

bankCase("preservesRecordedAgreementProductVectors", async (bank) => {
  const cases = await vectors<{
    input: Facts;
    expected: Facts;
    bands: number[];
  }>("agreement-product-cases.json", 12);
  for (const row of cases) {
    const result = await bank.call("previewAgreementProduct", row.input);
    for (const [field, value] of Object.entries(row.expected))
      equalFact(at(result, "agreementProduct." + field), value);
    expect(row.bands).toHaveLength(5);
    for (const [index, product] of row.bands.entries())
      equalFact(at(result, "agreementBands[" + index + "].product"), product);
  }
});

bankCase("preservesRecordedKernelVectors", async (bank) => {
  const cases = await vectors<{
    request: Facts;
    account: Facts;
    expected: Facts;
  }>("deposit-kernel-cases.json", 15);
  for (const row of cases) {
    const result = await bank.call("previewDeposit", {
      depositRequest: row.request,
      depositAccount: row.account,
    });
    for (const [field, value] of Object.entries(row.expected))
      equalFact(at(result, "depositPlan." + field), value);
  }
});

bankCase("testEntryInvokesOneGeneratedAtomicService", async (bank) => {
  const { calculateDepositPlan } = await import("../src/rules");
  const { readDepositAccount, readDepositPlan, readDepositRequest } =
    await import("../src/model");
  const plan = readDepositPlan({});
  calculateDepositPlan(
    readDepositRequest({ amount: 25 }),
    readDepositAccount(defaultFixture("bankdeposit", "DepositAccount", {})),
    plan,
  );
  expect(plan.newInterestBase?.eq(25)).toBe(true);
  expect(
    await bank.test.db.selectFrom("DEPOSIT_ACCOUNTS").selectAll().execute(),
  ).toHaveLength(0);
});

bankCase("calendarUsesStartIncludedAndEndExcluded", async (bank) => {
  const result = await bank.call("previewInterestProduct", {
    start: { encoded: 20260228 },
    end: { encoded: 20260302 },
    interestCalendar: { convention: "ACT" },
    normal: { amount: 123.45, unit: 10 },
  });
  equalFact(at(result, "normal.days"), 2);
  equalFact(at(result, "interestProduct.product"), 240);
});

bankCase("invalidCalendarIsBusinessCheck", async (bank) => {
  await bank.reject(
    "previewInterestProduct",
    {
      start: { encoded: 20260230 },
      end: { encoded: 20260302 },
      interestCalendar: { convention: "ACT" },
      normal: { amount: 10, unit: 1 },
    },
    "EE374",
  );
});

bankCase("preservesArchivedInterestUnitTruncation", async (bank) => {
  for (const [amount, unit, truncated, product] of [
    [199.999, 100, 100, 200],
    [10, 3, 9, 18],
  ]) {
    const result = await bank.call("previewUnitInterest", {
      normal: { amount, unit, days: 2 },
    });
    equalFact(at(result, "interestProduct.qualifiedAmount"), truncated);
    equalFact(at(result, "interestProduct.product"), product);
  }
});

bankCase("preservesAllThirtyArchivedCalendarCases", async (bank) => {
  type Calendar = {
    start: number;
    end: number;
    convention: string;
    expectedCode: string;
    expectedDays: number;
  };
  for (const row of await vectors<Calendar>("bank-calendar-cases.json", 30)) {
    const input = {
      start: { encoded: row.start },
      end: { encoded: row.end },
      interestCalendar: { convention: row.convention },
      normal: { amount: 100, unit: 1 },
    };
    if (row.expectedCode)
      await bank.reject("previewInterestProduct", input, row.expectedCode);
    else
      equalFact(
        at(await bank.call("previewInterestProduct", input), "normal.days"),
        row.expectedDays,
      );
  }
});

bankCase("preservesOriginalFeeIncludingFractionalAmount", async (bank) => {
  for (const fee of [0, 2, 1.005]) {
    const result = await bank.call("quoteCashReversal", {
      cashDepositAgreement: { fee },
    });
    equalFact(at(result, "cashReversalAgreement.refundAmount"), fee);
    equalFact(at(result, "cashDepositAgreement.fee"), fee);
  }
});

bankCase("preservesCapacityAndNegativeBalanceRejectionOrder", async (bank) => {
  const cases = [
    [
      { interestBase: 5 },
      { amount: 10, interestBaseDelta: 10 },
      { overdraftPermitted: false },
      "ES020",
    ],
    [
      { interestBase: 5 },
      { amount: 10, interestBaseDelta: 10 },
      { overdraftPermitted: true, overdraftLimit: 10 },
      "EN249",
    ],
    [
      { interestBase: 100, overdraftPrincipal: -50 },
      { amount: 50, interestBaseDelta: 0, principalPaid: 50 },
      { overdraftPermitted: true, overdraftLimit: 100 },
      "EN177",
    ],
  ] as const;
  for (const [
    depositAccount,
    cashDepositAgreement,
    depositReversalCapacity,
    code,
  ] of cases) {
    await bank.reject(
      "assessCashReversalFunding",
      { depositAccount, cashDepositAgreement, depositReversalCapacity },
      code,
    );
  }
});

bankCase("rejectsForgedOriginalMovementBeforeCalculation", async (bank) => {
  await bank.reject(
    "assessCashReversalFunding",
    {
      cashDepositAgreement: { amount: 11, interestBaseDelta: 10 },
    },
    "ORIGINAL_DEPOSIT_MOVEMENT_NOT_BALANCED",
  );
});

const subjects = [
  "DEMO.CASH",
  "DEMO.DEPOSIT_LIABILITY",
  "DEMO.DEPOSIT_LIABILITY",
  "DEMO.OVERDRAFT_PRINCIPAL",
  "DEMO.OVERDRAFT_INTEREST",
  "DEMO.COLLECTION_INTEREST",
  "DEMO.CASH",
  "DEMO.FEE_INCOME",
];
const archivedLines = () =>
  subjects.map((subject, index) => ({
    subject,
    slot: index + 1,
    side: [0, 1, 6].includes(index) ? "Debit" : "Credit",
    amount: 999,
  }));

bankCase("preservesSixArchivedPostingAllocations", async (bank) => {
  type Posting = {
    request: Facts;
    account: Facts;
    fee: number;
    expected: number[];
    total: number;
  };
  for (const row of await vectors<Posting>("posting-rules-cases.json", 6)) {
    const plan = await bank.call("previewDeposit", {
      depositRequest: row.request,
      depositAccount: row.account,
    });
    const accounting = await bank.call("previewDepositAllocation", {
      depositRequest: row.request,
      depositPlan: at(plan, "depositPlan"),
    });
    const lines = archivedLines();
    const result = await bank.call("previewDepositPostings", {
      depositAccounting: at(accounting, "depositAccounting"),
      depositFeePlan: { fee: row.fee },
      depositPostingLines: lines,
    });
    for (const [index, original] of lines.entries()) {
      const line = "depositPostingLines[" + index + "].";
      equalFact(at(result, line + "amount"), Number(row.expected[index]));
      equalFact(at(result, line + "subject"), original.subject);
      equalFact(at(result, line + "side"), original.side);
      equalFact(at(result, line + "slot"), original.slot);
    }
    equalFact(at(result, "depositPostingTotals.debit"), Number(row.total));
    equalFact(at(result, "depositPostingTotals.credit"), Number(row.total));
  }
});

bankCase("rejectsWrongSideAndMissingSubjectBeforeCalculation", async (bank) => {
  const wrongSide = archivedLines();
  wrongSide[0].side = "Credit";
  await bank.reject(
    "previewDepositPostings",
    { depositPostingLines: wrongSide },
    "INVALID_DEPOSIT_POSTING_SIDE",
  );

  const noSubject = archivedLines().map((line, index) => ({
    ...line,
    subject: index === 0 ? null : line.subject,
  }));
  await bank.reject(
    "previewDepositPostings",
    { depositPostingLines: noSubject },
    "INVALID_DEPOSIT_POSTING_RULES",
  );
});

bankCase("rejectsForgedTotalsAndMissingAllocation", async (bank) => {
  await bank.reject(
    "previewDepositPostings",
    { depositAccounting: { transactionAmount: 10 } },
    "DEPOSIT_ACCOUNTING_TOTAL_MISMATCH",
  );
  await bank.reject(
    "previewDepositPostings",
    {
      depositAccounting: { transactionAmount: 10, fundingTotal: 10 },
    },
    "DEPOSIT_ACCOUNTING_NOT_BALANCED",
  );
});

bankCase(
  "coreReversalKeepsClosureCancellationAndFrozenExceptionPrecedence",
  async (bank) => {
    for (const [status, cancelledOn, transactionPrefix, code] of [
      ["CLOSED", 0, "SA01102", "EO082"],
      ["ACTIVE", 20261007, "SA01102", "EN113"],
      ["FROZEN", 0, "SA01102", "EN111"],
      ["FROZEN", 0, "SA01116", null],
      ["FROZEN", 20261007, "SA01116", "EN113"],
    ] as const) {
      const input = {
        accountEligibility: { status },
        cashAccountControl: { cancelledOn },
        depositOperatorFacts: { transactionPrefix },
      };
      if (code) await bank.reject("assessReversalEligibility", input, code);
      else await bank.call("assessReversalEligibility", input);
    }
  },
);

bankCase("coreReversalAndFrontControlRemainIndependentChecks", async (bank) => {
  const facts = {
    cashAccountControl: {
      controllingInstitution: "001",
      controlStatus: "Locked",
    },
    accountEligibility: { status: "ACTIVE" },
  };
  await bank.call("assessReversalEligibility", {
    ...facts,
    depositOperatorFacts: { transactionPrefix: "SA01102" },
  });
  await bank.reject(
    "assessCashDeposit",
    { ...facts, depositRequest: { amount: 1 } },
    "EN432",
  );
});

bankCase("reversalRangeAndDocumentNoticeRulesStayVisible", async (bank) => {
  const input = {
    depositBankProfile: {
      normalSavings: true,
      openingBranch: "001",
      depositRange: "SameBranch",
      passbookLoss: "Written",
    },
    depositOperatorFacts: {
      branch: "001",
      transactionPrefix: "SA01116",
      mode: "Online",
      numericTeller: true,
    },
  };
  const result = await bank.call("assessBankQualification", input);
  equalFact(at(result, "depositNotices.passbookWarning"), "WN201");
  await bank.reject(
    "assessBankQualification",
    {
      ...input,
      depositOperatorFacts: { ...input.depositOperatorFacts, branch: "002" },
    },
    "EN134",
  );
});

bankCase(
  "preservesReversalDatesCountsAndProductsWithoutMutatingInputs",
  async (bank) => {
    for (const [
      count,
      dailyCash,
      date,
      overnightMode2,
      addedProduct,
      nextCount,
      nextDate,
      nextCash,
      normal,
      actual,
      institution,
    ] of [
      [3, 100, 20261008, false, 0, 5, 20261008, 0, 2200, 2100, false],
      [1, 900, 20261008, false, 50, 3, 20261006, 300, 2150, 2050, false],
      [1, 600, 20261007, true, 0, 3, 20261007, 0, 2200, 2100, true],
      [2, 600, 20261007, false, 0, 4, 20261007, 0, 2200, 2100, false],
    ] as const) {
      const input = {
        cashDepositAgreement: {
          amount: 600,
          transactionDate: 20261007,
          previousTransactionDate: 20261006,
          settledDetailCount: 1,
          addedBackdatedProduct: addedProduct,
        },
        cashReversalAgreement: {
          newDetailItems: 2,
          businessDate: date,
          overnightMode2,
        },
        accountEligibility: {
          detailCount: count,
          cashDepositedToday: dailyCash,
        },
        depositAccrualState: { normalProduct: 2200, overdraftProduct: 100 },
      };
      const result = await bank.call("previewCashReversalMetadata", input);
      for (const [participant, fields] of Object.entries(input))
        for (const [field, value] of Object.entries(fields))
          equalFact(at(result, participant + "." + field), value);
      for (const [field, value] of Object.entries({
        detailCount: nextCount,
        lastTransactionDate: nextDate,
        cashDepositedToday: nextCash,
        normalProduct: normal,
        actualProduct: actual,
        reverseInstitutionLimit: institution,
      }))
        equalFact(at(result, "cashReversalMetadataPlan." + field), value);
    }
  },
);

bankCase("rejectsInsufficientProductBeforeCalculation", async (bank) => {
  await bank.reject(
    "previewCashReversalMetadata",
    {
      cashDepositAgreement: { addedBackdatedProduct: 2200.001 },
      cashReversalAgreement: { newDetailItems: 2 },
      depositAccrualState: { normalProduct: 2200, overdraftProduct: 100 },
    },
    "EN097",
  );
});

bankCase(
  "invalidBandsAndOverlapLeaveAllParticipantsUnchanged",
  async (bank) => {
    for (const index of [14, 15, 16, 17]) {
      const bands = [5, 4, 3, 2, 1].map((slot) => ({
        slot,
        threshold: slot * 100,
        product: 999,
      }));
      if (index === 14) bands.pop();
      if (index === 15) [bands[0], bands[1]] = [bands[1], bands[0]];
      if (index === 16) bands[4].threshold = -1;
      const facts = {
        normal: { amount: 650, unit: 1, days: 10 },
        overlap: { amount: 650, unit: 1, days: index === 17 ? 11 : 4 },
        agreementPolicy: { enabled: true, mode: "2", currency: "CNY" },
        agreementBands: bands,
      };
      const before = structuredClone(facts);
      await bank.reject(
        "previewAgreementProduct",
        facts,
        index === 17 ? "INVALID_AGREEMENT_PERIOD" : "INVALID_AGREEMENT_BANDS",
      );
      expect(facts).toEqual(before);
    }
  },
);

bankCase(
  "repaymentPostingsIncludeBankInterestAndPrincipalCounterparts",
  async (bank) => {
    const request = { amount: 100 };
    const calculation = await bank.call("previewDeposit", {
      depositRequest: request,
      depositAccount: {
        loanState: "NORMAL",
        overdraftInterest: -10,
        collectionInterest: -5,
        overdraftPrincipal: -20,
        overdraftExposure: 20,
      },
    });
    const classified = await bank.call("previewDepositAllocation", {
      depositRequest: request,
      depositPlan: at(calculation, "depositPlan"),
    });
    const postingSubjects = [
      "CASH_SETTLEMENT",
      "DEPOSIT_DECREASE",
      "CUSTOMER_DEPOSIT",
      "OVERDRAFT_PRINCIPAL_RECEIVABLE",
      "OVERDRAFT_INTEREST_RECEIVABLE",
      "COLLECTION_INTEREST_RECEIVABLE",
      "FEE_SETTLEMENT",
      "FEE_INCOME",
    ];
    const result = await bank.call("previewDepositPostings", {
      depositAccounting: at(classified, "depositAccounting"),
      depositPostingLines: archivedLines().map((item, index) => ({
        ...item,
        subject: postingSubjects[index],
      })),
    });
    for (const [index, amount] of [100, 0, 65, 20, 10, 5, 0, 0].entries())
      equalFact(
        at(result, "depositPostingLines[" + index + "].amount"),
        amount,
      );
    equalFact(at(result, "depositPostingTotals.debit"), 100);
    equalFact(at(result, "depositPostingTotals.credit"), 100);
  },
);
