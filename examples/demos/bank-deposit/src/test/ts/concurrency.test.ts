import { sql } from "kysely";
import { expect, vi } from "vitest";
import { at, bankCase, equalFact, type Facts } from "./bank-test";
import { accountInputs, deposit, opening, reversal } from "./inputs";

const hooks = vi.hoisted(() => new Map<string, () => Promise<void>>());
vi.mock("../src/trace", async (importOriginal) => {
  const { traceInvocation } =
    await importOriginal<typeof import("../src/trace")>();
  const traceWithGate: typeof traceInvocation = async (
    service,
    bindings,
    operation,
  ) => {
    await hooks.get(service)?.();
    return traceInvocation(service, bindings, operation);
  };
  return { traceInvocation: traceWithGate };
});

function gateSignal() {
  let resolve!: () => void;
  const promise = new Promise<void>((ready) => {
    resolve = ready;
  });
  return { promise, resolve };
}

async function concurrent(
  scene: string,
  actions: [() => Promise<Facts>, () => Promise<Facts>],
) {
  const gate = gateSignal();
  let arrivals = 0;
  hooks.set("bankdeposit." + scene, async () => {
    if (++arrivals === 2) gate.resolve();
    await gate.promise;
  });
  try {
    const replies = await Promise.all(actions.map((action) => action()));
    expect(arrivals).toBe(2);
    return replies;
  } finally {
    hooks.delete("bankdeposit." + scene);
  }
}

bankCase(
  "concurrentSameAccountRejectsStaleFactsAndAllowsFreshRetry",
  async (bank) => {
    await bank.open();
    const [first, second] = await concurrent("prepareDepositAgreement", [
      bank.prepare("depositCash", deposit(100)).execute,
      bank.prepare("depositCash", deposit(200)).execute,
    ]);
    const outcome = (reply: Facts) =>
      at(reply, "cashDepositAgreement.resultInfo.status");
    expect([outcome(first), outcome(second)].sort()).toEqual([
      "FAILED",
      "SUCCEEDED",
    ]);
    const firstWon = outcome(first) === "SUCCEEDED";
    const loser = firstWon ? second : first;
    equalFact(at(loser, "cashDepositAgreement.resultInfo.handled"), true);
    equalFact(
      at(loser, "cashDepositAgreement.resultInfo.failure.transactionOutcome"),
      "ROLLED_BACK",
    );
    const committed = firstWon ? 100 : 200;
    const saved = await bank.balances();
    equalFact(at(saved, "depositAccount.interestBase"), committed);
    equalFact(at(saved, "cashSettlementAccount.balance"), -committed);
    equalFact(at(saved, "accountEligibility.detailCount"), 1);
    equalFact(at(saved, "accountEligibility.accountBalance"), committed);
    const retry = await bank.call("depositCash", deposit(firstWon ? 200 : 100));
    equalFact(outcome(retry), "SUCCEEDED");
    equalFact(at(retry, "depositAccount.interestBase"), 300);
    equalFact(at(retry, "accountEligibility.detailCount"), 2);
  },
);

bankCase("concurrentReversalsCannotRemoveOriginalFundsTwice", async (bank) => {
  await bank.open();
  const paid = await bank.call("depositCash", deposit(100));
  const input = reversal(
    at(paid, "cashDepositAgreement.depositNumber"),
    20261007,
  );
  const results = await concurrent("prepareCashReversalPostings", [
    bank.prepare("reverseCash", input).execute,
    bank.prepare("reverseCash", input).execute,
  ]);
  const status = "cashReversalAgreement.resultInfo.status";
  const winner = results.find((result) => at(result, status) === "SUCCEEDED");
  const loser = results.find((result) => at(result, status) === "FAILED");
  expect(winner).toBeDefined();
  expect(loser).toBeDefined();
  equalFact(
    at(loser, "cashReversalAgreement.resultInfo.failure.recoveryStatus"),
    "ROLLED_BACK",
  );
  equalFact(at(loser, "cashReversalAgreement.resultInfo.handled"), true);
  const saved = await bank.call("readCashReversal", {
    cashReversalAgreement: {
      reversalNumber: at(winner, "cashReversalAgreement.reversalNumber"),
    },
  });
  expect(at(saved, "cashReversalPostingLines")).toHaveLength(8);
  expect(
    await bank.test.db.selectFrom("CASH_REVERSALS").selectAll().execute(),
  ).toHaveLength(1);
  const balances = await bank.balances();
  equalFact(at(balances, "depositAccount.interestBase"), 0);
  equalFact(at(balances, "cashSettlementAccount.balance"), 0);
});

bankCase(
  "concurrentIndependentAccountsKeepFundsAndRecordsSeparate",
  async (bank) => {
    await bank.open();
    await bank.call("openDepositAccount", opening("ACCOUNT-002", "CASH-002"));
    const [first, second] = await concurrent("prepareDepositAgreement", [
      bank.prepare("depositCash", deposit(100)).execute,
      bank.prepare("depositCash", {
        ...deposit(200),
        ...accountInputs("ACCOUNT-002", "CASH-002"),
      }).execute,
    ]);
    expect(at(first, "cashDepositAgreement.depositNumber")).not.toEqual(
      at(second, "cashDepositAgreement.depositNumber"),
    );
    for (const [reply, owner, settlement, balance] of [
      [first, "ACCOUNT-001", "CASH-001", 100],
      [second, "ACCOUNT-002", "CASH-002", 200],
    ] as const) {
      equalFact(
        at(reply, "cashDepositAgreement.resultInfo.status"),
        "SUCCEEDED",
      );
      equalFact(at(reply, "cashDepositAgreement.account.accountNumber"), owner);
      const saved = await bank.call(
        "readDepositAccount",
        accountInputs(owner, settlement),
      );
      equalFact(at(saved, "depositAccount.interestBase"), balance);
      equalFact(at(saved, "cashSettlementAccount.balance"), -balance);
      equalFact(at(saved, "accountEligibility.detailCount"), 1);
    }
  },
);

for (const [name, changeReceipt] of [
  ["interveningDepositInvalidatesPreparedReversalWithoutOverwritingIt", false],
  ["changedOriginalReceiptInvalidatesPreparedReversal", true],
] as const) {
  bankCase(name, async (bank) => {
    await bank.open();
    const paid = await bank.call("depositCash", deposit(100));
    const number = at(paid, "cashDepositAgreement.depositNumber");
    expect(typeof number).toBe("string");
    const input = reversal(number, 20261007);
    const reached = gateSignal();
    const resume = gateSignal();
    hooks.set("bankdeposit.prepareCashReversalPostings", async () => {
      reached.resolve();
      await resume.promise;
    });
    const attempt = bank.prepare("reverseCash", input).execute();
    const depositReceipt = { cashDepositAgreement: { depositNumber: number } };
    const changeFee = (fee: string) =>
      bank.test.db
        .updateTable("CASH_DEPOSITS")
        .set({ FEE: fee, SPP_VERSION: sql<string>`"SPP_VERSION" + 1` })
        .where("DEPOSITNUMBER", "=", String(number))
        .executeTakeFirstOrThrow();
    let intervening: Facts | undefined;
    try {
      await Promise.race([
        reached.promise,
        attempt.then(() => {
          throw new Error("Reversal bypassed the prepared boundary");
        }),
      ]);
      if (changeReceipt) expect((await changeFee("1")).numUpdatedRows).toBe(1n);
      else {
        intervening = await bank.call("depositCash", deposit(5));
        equalFact(
          at(intervening, "cashDepositAgreement.resultInfo.status"),
          "SUCCEEDED",
        );
      }
    } finally {
      hooks.delete("bankdeposit.prepareCashReversalPostings");
      resume.resolve();
    }
    const stale = await attempt;
    equalFact(at(stale, "cashReversalAgreement.resultInfo.status"), "FAILED");
    equalFact(at(stale, "cashReversalAgreement.resultInfo.handled"), true);
    equalFact(
      at(await bank.balances(), "depositAccount.interestBase"),
      changeReceipt ? 100 : 105,
    );
    const original = await bank.call("readCashDeposit", depositReceipt);
    equalFact(at(original, "cashDepositAgreement.reversed"), false);
    if (changeReceipt) {
      equalFact(at(original, "cashDepositAgreement.fee"), 1);
      expect((await changeFee("0")).numUpdatedRows).toBe(1n);
    }
    const retried = await bank.call("reverseCash", input);
    equalFact(
      at(retried, "cashReversalAgreement.resultInfo.status"),
      "SUCCEEDED",
    );
    equalFact(
      at(retried, "depositAccount.interestBase"),
      changeReceipt ? 0 : 5,
    );
    if (intervening) {
      const remaining = await bank.call("readCashDeposit", {
        cashDepositAgreement: {
          depositNumber: at(intervening, "cashDepositAgreement.depositNumber"),
        },
      });
      expect(at(remaining, "depositPostingLines")).toHaveLength(8);
    }
  });
}
