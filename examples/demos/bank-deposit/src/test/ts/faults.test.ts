import { sql } from "kysely";
import { expect } from "vitest";
import { at, bankCase, equalFact, type BankTest } from "./bank-test";
import { deposit, reversal } from "./inputs";

type FaultTable =
  | "CASH_DEPOSITS"
  | "CASH_REVERSALS"
  | "CASH_POSTINGS"
  | "CASH_REVERSAL_POSTINGS"
  | "CASH_FAILURES";

async function arm(bank: BankTest, table: FaultTable, when = 1) {
  const db = bank.test.db;
  const suffix = table.toLowerCase();
  const sequence = "attempts_" + suffix;
  const action = "reject_" + suffix;
  await sql.raw("CREATE SEQUENCE " + sequence).execute(db);
  await sql
    .raw(
      "CREATE FUNCTION " +
        action +
        "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN " +
        "IF nextval('" +
        sequence +
        "') = " +
        when +
        " THEN RAISE EXCEPTION 'Fixture write failure'; END IF; " +
        "RETURN NEW; END; $$",
    )
    .execute(db);
  await sql
    .raw(
      'CREATE TRIGGER reject_fixture AFTER INSERT ON "' +
        table +
        '" FOR EACH ROW EXECUTE FUNCTION ' +
        action +
        "()",
    )
    .execute(db);
  return {
    attempts: async () =>
      Number(
        (
          await sql
            .raw<{ last_value: string }>("SELECT last_value FROM " + sequence)
            .execute(db)
        ).rows[0].last_value,
      ),
    disable: async () =>
      sql.raw('DROP TRIGGER reject_fixture ON "' + table + '"').execute(db),
  };
}

async function storedFailure(
  bank: BankTest,
  result: unknown,
  agreement: string,
) {
  const number = at(result, "cashFailureRecord.handlingNumber");
  expect(number).toEqual(expect.any(String));
  expect(number).not.toBe("");
  const stored = await bank.call("readCashFailure", {
    cashFailureRecord: { handlingNumber: number },
  });
  equalFact(at(stored, "cashFailureRecord.handlingState"), "NOT_COMPLETED");
  const kind = agreement === "cashDepositAgreement" ? "deposit" : "reversal";
  const primary = at(result, agreement + ".resultInfo.failure.code");
  expect(primary).toEqual(expect.any(String));
  expect(primary).not.toBe("");
  for (const field of [
    "code",
    "reason",
    "serviceName",
    "resourceName",
    "phase",
    "transactionOutcome",
    "recoveryStatus",
  ]) {
    equalFact(
      at(stored, "cashFailureRecord." + kind + ".resultInfo.failure." + field),
      at(result, agreement + ".resultInfo.failure." + field),
    );
  }
}

async function checkRolledBack(
  bank: BankTest,
  result: unknown,
  agreement: string,
  reversing: boolean,
) {
  equalFact(at(result, agreement + ".resultInfo.status"), "FAILED");
  equalFact(
    at(result, agreement + ".resultInfo.failure.recoveryStatus"),
    "ROLLED_BACK",
  );
  equalFact(at(result, agreement + ".resultInfo.handled"), true);
  equalFact(at(result, "cashFailureRecord.handlingState"), "NOT_COMPLETED");
  const totals = await bank.balances();
  equalFact(at(totals, "depositAccount.interestBase"), reversing ? 100 : 0);
  equalFact(at(totals, "cashSettlementAccount.balance"), reversing ? -100 : 0);
}

for (const [name, table, reversing] of [
  [
    "storageFailureRollsBackFundsAndRunsSourceFailureDisposition",
    "CASH_DEPOSITS",
    false,
  ],
  [
    "reversalPostingFailureRestoresFundsAndExposesOrdinaryStageOutcome",
    "CASH_REVERSAL_POSTINGS",
    true,
  ],
  [
    "reversalReceiptInsertFailurePreservesFundsAndReportsRecovery",
    "CASH_REVERSALS",
    true,
  ],
] as const) {
  bankCase(name, async (bank) => {
    await bank.open();
    const number = reversing
      ? at(
          await bank.call("depositCash", deposit(100)),
          "cashDepositAgreement.depositNumber",
        )
      : null;
    const fault = await arm(bank, table);
    const agreement = reversing
      ? "cashReversalAgreement"
      : "cashDepositAgreement";
    const scene = reversing ? "reverseCash" : "depositCash";
    const input = reversing ? reversal(number, 20261007) : deposit(100);
    const dispatch = () =>
      bank.remote(scene, input, "BANK-FAILURE", "WRITE-FAILURE");
    const initial = await dispatch();
    const result = initial.reply;
    expect(initial.replayed).toBe(false);
    expect(await fault.attempts()).toBe(1);
    await checkRolledBack(bank, result, agreement, reversing);
    await storedFailure(bank, result, agreement);
    const replay = await dispatch();
    expect(replay.replayed).toBe(true);
    equalFact(
      at(replay.reply, "cashFailureRecord.handlingNumber"),
      at(result, "cashFailureRecord.handlingNumber"),
    );
    equalFact(
      at(replay.reply, agreement + ".resultInfo"),
      at(result, agreement + ".resultInfo"),
    );
    const business = reversing ? "reversal" : "deposit";
    const failure =
      "cashFailureRecord." + business + ".resultInfo.failure.code";
    equalFact(at(replay.reply, failure), at(result, failure));
    expect(await fault.attempts()).toBe(1);
    expect(
      await bank.test.db.selectFrom("CASH_FAILURES").selectAll().execute(),
    ).toHaveLength(1);
    expect(
      await bank.test.db.selectFrom(table).selectAll().execute(),
    ).toHaveLength(0);
    if (reversing) {
      const original = await bank.call("readCashDeposit", {
        cashDepositAgreement: { depositNumber: number },
      });
      equalFact(at(original, "cashDepositAgreement.reversed"), false);
      await fault.disable();
      const retry = await bank.call("reverseCash", reversal(number, 20261007));
      equalFact(
        at(retry, "cashReversalAgreement.resultInfo.status"),
        "SUCCEEDED",
      );
      equalFact(at(retry, "depositAccount.interestBase"), 0);
    }
  });
}

for (const reversing of [false, true]) {
  const name = reversing
    ? "partialReversalPostingFailureRestoresMoney"
    : "partialDepositPostingFailureRestoresMoney";
  bankCase(name, async (bank) => {
    await bank.open();
    const number = reversing
      ? at(
          await bank.call("depositCash", deposit(100)),
          "cashDepositAgreement.depositNumber",
        )
      : null;
    const table = reversing ? "CASH_REVERSAL_POSTINGS" : "CASH_POSTINGS";
    const agreement = reversing
      ? "cashReversalAgreement"
      : "cashDepositAgreement";
    const fault = await arm(bank, table, 4);
    const scenario = reversing ? "reverseCash" : "depositCash";
    const input = reversing ? reversal(number, 20261007) : deposit(100);
    const failed = await bank.call(scenario, input);
    expect(await fault.attempts()).toBe(4);
    await checkRolledBack(bank, failed, agreement, reversing);
    expect(
      await bank.test.db.selectFrom(table).selectAll().execute(),
    ).toHaveLength(0);
    if (reversing) {
      const original = await bank.call("readCashDeposit", {
        cashDepositAgreement: { depositNumber: number },
      });
      equalFact(at(original, "cashDepositAgreement.reversed"), false);
      expect(
        await bank.test.db.selectFrom("CASH_POSTINGS").selectAll().execute(),
      ).toHaveLength(8);
    }
    await fault.disable();
    const retry = await bank.call(scenario, input);
    equalFact(at(retry, agreement + ".resultInfo.status"), "SUCCEEDED");
    equalFact(at(retry, "depositAccount.interestBase"), reversing ? 0 : 100);
    expect(
      await bank.test.db.selectFrom(table).selectAll().execute(),
    ).toHaveLength(8);
  });
}

for (const reversing of [false, true]) {
  const name = reversing
    ? "reversalFailureRecordUnavailablePreservesPrimaryFailure"
    : "depositFailureRecordUnavailablePreservesPrimaryFailure";
  bankCase(name, async (bank) => {
    await bank.open();
    const number = reversing
      ? at(
          await bank.call("depositCash", deposit(100)),
          "cashDepositAgreement.depositNumber",
        )
      : null;
    const primary = await arm(
      bank,
      reversing ? "CASH_REVERSAL_POSTINGS" : "CASH_DEPOSITS",
    );
    const disposition = await arm(bank, "CASH_FAILURES");
    const request = bank.prepare(
      reversing ? "reverseCash" : "depositCash",
      reversing ? reversal(number, 20261007) : deposit(100),
    );
    await expect(request.execute()).rejects.toThrow("Fixture write failure");
    expect(await primary.attempts()).toBe(1);
    expect(await disposition.attempts()).toBe(1);
    const agreement = reversing
      ? "cashReversalAgreement"
      : "cashDepositAgreement";
    equalFact(
      at(request.participants, agreement + ".resultInfo.status"),
      "FAILED",
    );
    equalFact(
      at(request.participants, agreement + ".resultInfo.handled"),
      false,
    );
    equalFact(
      at(
        request.participants,
        agreement + ".resultInfo.failure.recoveryStatus",
      ),
      "ROLLED_BACK",
    );
    expect(
      at(
        request.participants,
        agreement + ".resultInfo.failure.suppressedCodes",
      ),
    ).toHaveLength(1);
    const totals = await bank.balances();
    equalFact(at(totals, "depositAccount.interestBase"), reversing ? 100 : 0);
    equalFact(
      at(totals, "cashSettlementAccount.balance"),
      reversing ? -100 : 0,
    );
    expect(
      await bank.test.db.selectFrom("CASH_FAILURES").selectAll().execute(),
    ).toHaveLength(0);
  });
}

bankCase(
  "nonzeroAccrualRespectsLocalRollbackAndSplitRecoveryBoundary",
  async (bank) => {
    await bank.open();
    await bank.call("depositCash", deposit(100));
    const input = deposit(50);
    input.businessDay.date = 20261008;
    input.depositRequest = { amount: 50, currency: "CNY", valueDate: 20261008 };
    const fault = await arm(bank, "CASH_DEPOSITS");
    const failed = await bank.call("depositCash", input);
    expect(await fault.attempts()).toBe(1);
    equalFact(at(failed, "cashDepositAgreement.resultInfo.status"), "FAILED");
    equalFact(at(failed, "cashDepositAgreement.resultInfo.handled"), true);
    equalFact(
      at(failed, "cashDepositAgreement.resultInfo.failure.recoveryStatus"),
      "ROLLED_BACK",
    );
    await storedFailure(bank, failed, "cashDepositAgreement");
    const balances = await bank.balances();
    equalFact(at(balances, "depositAccount.interestBase"), 100);
    equalFact(at(balances, "cashSettlementAccount.balance"), -100);
    equalFact(at(balances, "depositAccrualState.normalProduct"), 0);
    equalFact(at(balances, "depositAccrualState.lastProductDate"), 20261007);
    expect(
      await bank.test.db.selectFrom("CASH_DEPOSITS").selectAll().execute(),
    ).toHaveLength(1);
    expect(
      await bank.test.db.selectFrom("CASH_POSTINGS").selectAll().execute(),
    ).toHaveLength(8);
    await fault.disable();
    const retry = await bank.call("depositCash", input);
    equalFact(at(retry, "cashDepositAgreement.resultInfo.status"), "SUCCEEDED");
    equalFact(at(retry, "depositAccount.interestBase"), 150);
    equalFact(
      at(await bank.balances(), "depositAccrualState.normalProduct"),
      100,
    );
  },
);
