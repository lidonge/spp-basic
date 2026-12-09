import { sql } from "kysely";
import { expect } from "vitest";
import {
  at,
  bankCase,
  equalFact,
  type BankTest,
  type Facts,
} from "./bank-test";
import { deposit, reversal } from "./inputs";

async function conserved(bank: BankTest) {
  const journal = await sql<{
    entries: string;
  }>`SELECT count(*) AS entries FROM "SPP_TRANSFER_JOURNAL"`.execute(
    bank.test.db,
  );
  expect(Number(journal.rows[0].entries)).toBeGreaterThan(0);
  const amount = await sql<{ balance: string }>`
    SELECT (
      SELECT sum("INTERESTBASE" + "FROZENAMOUNT" + "AUTHORIZEDAMOUNT"
        + "OVERDRAFTINTEREST" + "COLLECTIONINTEREST" + "OVERDRAFTPRINCIPAL") FROM "DEPOSIT_ACCOUNTS")
      + (SELECT sum("BALANCE") FROM "CASH_SETTLEMENT_ACCOUNTS")
      + (SELECT sum("BALANCE") FROM "INTEREST_INCOME_ACCOUNTS")
      + (SELECT sum("BALANCE") FROM "COLLECTION_INCOME_ACCOUNTS")
      + (SELECT sum("BALANCE") FROM "PRINCIPAL_RECOVERY_ACCOUNTS") AS balance
  `.execute(bank.test.db);
  equalFact(amount.rows[0].balance, 0);
}

async function bookClaims(
  bank: BankTest,
  interest: number,
  collection: number,
  principal: number,
) {
  await bank.call("bookOverdraftClaims", {
    overdraftCharge: { interest, collection, principal },
    depositAccount: { accountNumber: "ACCOUNT-001" },
    cashSettlementAccount: { accountNumber: "CASH-001" },
    interestIncomeAccount: { accountNumber: "BANK-INTEREST" },
    collectionInterestIncomeAccount: { accountNumber: "BANK-COLLECTION" },
  });
  await conserved(bank);
}

function amounts(values: unknown, expected: Record<string, number>) {
  for (const [path, value] of Object.entries(expected))
    equalFact(at(values, path), value);
}

async function bankBalances(
  bank: BankTest,
  interest: number,
  collection: number,
  principal = 0,
) {
  amounts(await bank.balances(), {
    "interestIncomeAccount.balance": interest,
    "collectionInterestIncomeAccount.balance": collection,
    "principalRecoveryAccount.balance": principal,
  });
}

function reverseWithLimit(paid: Facts, date: number, limit = 1000) {
  return {
    ...reversal(at(paid, "cashDepositAgreement.depositNumber"), date),
    depositReversalCapacity: {
      overdraftPermitted: true,
      overdraftLimit: limit,
    },
  };
}

bankCase("exposureFollowsPartialRepaymentAndReversal", async (bank) => {
  await bank.open();
  await bookClaims(bank, 0, 0, 20);
  const paid = await bank.call("depositCash", deposit(10));
  equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
  amounts(paid, {
    "cashDepositAgreement.exposureDelta": -10,
    "cashDepositAgreement.principalPaid": 10,
    "depositAccount.overdraftExposure": 10,
  });
  const reversed = await bank.call(
    "reverseCash",
    reverseWithLimit(paid, 20261007, 20),
  );
  equalFact(
    at(reversed, "cashReversalAgreement.resultInfo.status"),
    "SUCCEEDED",
  );
  amounts(await bank.balances(), {
    "depositAccount.overdraftPrincipal": -20,
    "depositAccount.overdraftExposure": 20,
    "principalRecoveryAccount.balance": 0,
  });
});

bankCase("openingCannotCreateAnUnbookedClaim", async (bank) => {
  await bank.reject(
    "openDepositAccount",
    {
      bankAccount: { accountNumber: "ACCOUNT-001" },
      depositAccount: { overdraftInterest: -10 },
    },
    "E1155",
  );
});

for (const [name, sweep] of [
  ["repaymentClearsClaimsAndReversalRestoresDebt", false],
  ["reversalRestoresDebtAfterIncomeIsSwept", true],
] as const) {
  bankCase(name, async (bank) => {
    await bank.open();
    await bookClaims(bank, 10, 5, 20);
    const paid = await bank.call("depositCash", deposit(100));
    equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
    amounts(paid, {
      "depositAccount.interestBase": 65,
      "depositAccount.overdraftInterest": 0,
      "interestIncomeAccount.balance": 10,
    });
    await bankBalances(bank, 10, 5);
    await conserved(bank);
    if (sweep) {
      await bank.test.db
        .updateTable("INTEREST_INCOME_ACCOUNTS")
        .set({ BALANCE: "0" })
        .where("ACCOUNTNUMBER", "=", "BANK-INTEREST")
        .executeTakeFirstOrThrow();
    }
    const reversed = await bank.call(
      "reverseCash",
      reverseWithLimit(paid, 20261008),
    );
    equalFact(
      at(reversed, "cashReversalAgreement.resultInfo.status"),
      "SUCCEEDED",
    );
    await bankBalances(bank, sweep ? 0 : 10, 5);
    if (!sweep) await conserved(bank);
    amounts(await bank.balances(), {
      "depositAccount.interestBase": 0,
      "depositAccount.overdraftInterest": -10,
      "depositAccount.collectionInterest": -5,
      "depositAccount.overdraftPrincipal": -20,
      "depositAccount.overdraftExposure": 20,
    });
  });
}

bankCase("laterOrdinaryFailureRestoresClaimsAndCashTogether", async (bank) => {
  await bank.open();
  await bookClaims(bank, 10, 5, 20);
  const db = bank.test.db;
  await sql`CREATE FUNCTION reject_repayment_posting() RETURNS trigger LANGUAGE plpgsql AS $$
    BEGIN RAISE EXCEPTION 'Fixture posting failure'; END; $$`.execute(db);
  await sql`CREATE TRIGGER reject_repayment_posting BEFORE INSERT ON "CASH_POSTINGS"
    FOR EACH ROW EXECUTE FUNCTION reject_repayment_posting()`.execute(db);
  const failed = await bank.call("depositCash", deposit(100));
  equalFact(at(failed, "cashDepositAgreement.resultInfo.status"), "FAILED");
  equalFact(
    at(failed, "cashDepositAgreement.resultInfo.failure.recoveryStatus"),
    "ROLLED_BACK",
  );
  await bankBalances(bank, 10, 5);
  await conserved(bank);
  amounts(await bank.balances(), {
    "depositAccount.interestBase": 0,
    "depositAccount.overdraftInterest": -10,
    "depositAccount.overdraftPrincipal": -20,
  });
});

for (const [name, state, fractional] of [
  ["recordedOrdinaryDebtRepaymentAndReversal", "NORMAL", false],
  ["recordedBadDebtRepaymentAndReversal", "BAD_DEBT", false],
  ["recordedWrittenOffDebtRepaymentAndReversal", "WRITTEN_OFF", false],
  ["recordedFractionalDebtRepaymentAndReversal", "NORMAL", true],
] as const) {
  bankCase(name, async (bank) => {
    await bank.open();
    const interest = fractional ? 0.005 : 30;
    const collection = fractional ? 0.004 : 40;
    const principal = fractional ? 0.01 : 100;
    await bookClaims(bank, interest, collection, principal);
    const db = bank.test.db;
    await db
      .updateTable("DEPOSIT_ACCOUNTS")
      .set({ LOANSTATE: state })
      .where("ACCOUNTNUMBER", "=", "ACCOUNT-001")
      .executeTakeFirstOrThrow();
    await db
      .updateTable("ACCOUNT_ELIGIBILITY")
      .set({ DETAILCOUNT: 10, LASTTRANSACTIONDATE: 20261006 })
      .where("ACCOUNTNUMBER", "=", "ACCOUNT-001")
      .executeTakeFirstOrThrow();
    await db
      .updateTable("ACCOUNT_ACCRUAL")
      .set({ LASTPRODUCTDATE: 20261006 })
      .where("ACCOUNTNUMBER", "=", "ACCOUNT-001")
      .executeTakeFirstOrThrow();
    await bank.call("registerFeeSchedule", {
      depositFeeRate: {
        customerNumber: "DEBT-CUSTOMER",
        tariff: "TRF00001",
        fixedAmount: 2,
        minimum: 0,
        maximum: 100,
        discount: 1,
      },
    });
    const input = deposit(fractional ? 0.01 : 50);
    input.depositRequest.currency = "CNY";
    input.depositInterestPolicy.overdraftUnit = fractional ? 0.01 : 1;
    const paid = await bank.call("depositCash", {
      ...input,
      depositFeeParty: {
        ...input.depositFeeParty,
        customerNumber: "DEBT-CUSTOMER",
      },
      depositFeeContext: { ...input.depositFeeContext, branchNumber: "002" },
      depositOperatorFacts: { ...input.depositOperatorFacts, branch: "002" },
    });
    equalFact(at(paid, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
    equalFact(at(paid, "depositAccount.loanState"), state);
    await bankBalances(bank, interest, collection);
    await conserved(bank);
    amounts(paid, {
      "cashDepositAgreement.interestPaid": fractional
        ? 0.005
        : state === "NORMAL"
          ? 30
          : 0,
      "cashDepositAgreement.collectionPaid": fractional
        ? 0.004
        : state === "NORMAL"
          ? 20
          : 0,
      "cashDepositAgreement.principalPaid": fractional
        ? 0.001
        : state === "NORMAL"
          ? 0
          : 50,
      "accountEligibility.accountBalance": fractional ? -0.009 : -120,
    });
    const reversed = await bank.call(
      "reverseCash",
      reverseWithLimit(paid, 20261007),
    );
    equalFact(
      at(reversed, "cashReversalAgreement.resultInfo.status"),
      "SUCCEEDED",
    );
    await bankBalances(bank, interest, collection);
    await conserved(bank);
    amounts(await bank.balances(), {
      "depositAccount.overdraftInterest": -interest,
      "depositAccount.collectionInterest": -collection,
      "depositAccount.overdraftPrincipal": -principal,
      "depositAccount.overdraftExposure": principal,
      "accountEligibility.detailCount": 12,
      "accountEligibility.lastTransactionDate": 20261006,
      "accountEligibility.accountBalance": fractional ? -0.019 : -170,
      "depositAccrualState.overdraftProduct": fractional ? 0.01 : 100,
      "depositAccrualState.overdraftInterestProduct": fractional ? 0 : 70,
    });
    equalFact(at(reversed, "cashReversalAgreement.refundAmount"), 2);
    const postings = await bank.call("readCashReversal", {
      cashReversalAgreement: {
        reversalNumber: at(reversed, "cashReversalAgreement.reversalNumber"),
      },
    });
    expect(at(postings, "cashReversalPostingLines")).toHaveLength(8);
  });
}
