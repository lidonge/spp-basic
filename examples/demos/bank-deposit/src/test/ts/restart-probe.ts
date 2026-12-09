import assert from "node:assert/strict";
import { readFile, writeFile } from "node:fs/promises";
import { databaseUrl, openDatabase } from "../src/bootstrap";
import { decimal } from "../src/decimal";
import { bindFixture } from "./fixture-defaults";
import {
  accountInputs,
  deposit,
  opening,
  repaymentAccounts,
  reversal,
} from "./inputs";

function at(value: unknown, path: string): unknown {
  for (const key of path.split(".")) {
    assert(value !== null && typeof value === "object");
    value = Reflect.get(value, key);
  }
  return value;
}

async function run(schema: string, stateFile: string, stage: string) {
  assert.match(schema, /^spp_test_[a-f0-9]{32}$/);
  const db = openDatabase(databaseUrl(), schema);
  const call = (scene: string, input: Record<string, unknown>) =>
    bindFixture(db, "bankdeposit", scene, input).execute();
  try {
    if (stage === "setup" || stage === "setupCrash") {
      await call("openBankRepaymentAccounts", repaymentAccounts);
      await call("openDepositAccount", opening());
      const paid = await call("depositCash", deposit(100));
      assert.equal(
        at(paid, "cashDepositAgreement.resultInfo.status"),
        "SUCCEEDED",
      );
      const depositNumber = at(paid, "cashDepositAgreement.depositNumber");
      assert.equal(typeof depositNumber, "string");
      await writeFile(stateFile, JSON.stringify({ depositNumber }));
      if (stage === "setupCrash") process.exit(73);
      return;
    }
    const state: { depositNumber: string; reversalNumber?: string } =
      JSON.parse(await readFile(stateFile, "utf8"));
    const original = await call("readCashDeposit", {
      cashDepositAgreement: { depositNumber: state.depositNumber },
    });
    const balance = await call("readDepositAccount", accountInputs());
    if (stage === "reverse") {
      assert.equal(at(original, "cashDepositAgreement.reversed"), false);
      assert(
        decimal(String(at(original, "cashDepositAgreement.amount"))).eq(100),
      );
      assert(
        decimal(String(at(balance, "depositAccount.interestBase"))).eq(100),
      );
      const reversed = await call(
        "reverseCash",
        reversal(state.depositNumber, 20261008),
      );
      assert.equal(
        at(reversed, "cashReversalAgreement.resultInfo.status"),
        "SUCCEEDED",
      );
      const reversalNumber = at(
        reversed,
        "cashReversalAgreement.reversalNumber",
      );
      assert.equal(typeof reversalNumber, "string");
      await writeFile(stateFile, JSON.stringify({ ...state, reversalNumber }));
    } else {
      assert.equal(stage, "verify");
      assert.equal(at(original, "cashDepositAgreement.reversed"), true);
      const reversed = await call("readCashReversal", {
        cashReversalAgreement: { reversalNumber: state.reversalNumber },
      });
      assert.equal(at(reversed, "cashReversalPostingLines.length"), 8);
      assert(
        decimal(String(at(balance, "depositAccount.interestBase"))).isZero(),
      );
      assert(
        decimal(String(at(balance, "cashSettlementAccount.balance"))).isZero(),
      );
    }
  } finally {
    await db.destroy();
  }
}

void run(process.argv[2], process.argv[3], process.argv[4]).catch(
  (error: unknown) => {
    console.error(error);
    process.exitCode = 1;
  },
);
