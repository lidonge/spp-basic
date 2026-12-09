import { Kysely, PostgresDialect, sql } from "kysely";
import { Pool } from "pg";
import { expect, vi } from "vitest";
import { databaseUrl } from "../src/bootstrap";
import type { Database } from "../src/repository";
import { at, bankCase, equalFact } from "./bank-test";
import { bindFixture } from "./fixture-defaults";
import { deposit, reversal } from "./inputs";

const beforeCommit = vi.hoisted(() => ({ service: "", hit: false }));
vi.mock("../src/trace", async (importOriginal) => {
  const { traceInvocation } =
    await importOriginal<typeof import("../src/trace")>();
  const traceWithFault: typeof traceInvocation = async (
    service,
    bindings,
    operation,
  ) => {
    const result = await traceInvocation(service, bindings, operation);
    if (service === beforeCommit.service) {
      beforeCommit.hit = true;
      throw new Error("Fixture before commit");
    }
    return result;
  };
  return { traceInvocation: traceWithFault };
});

type Point = "beforeCommit" | "commitBefore" | "commitAfter" | "afterCommit";
class FaultDialect extends PostgresDialect {
  hit = false;
  private committed = false;

  constructor(
    schema: string,
    private readonly fault: Point,
  ) {
    super({
      pool: new Pool({
        connectionString: databaseUrl(),
        options: "-c search_path=" + schema,
      }),
    });
  }

  override createDriver() {
    const driver = super.createDriver();
    const commit = driver.commitTransaction.bind(driver);
    const release = driver.releaseConnection.bind(driver);
    driver.commitTransaction = async (connection) => {
      if (this.fault === "commitBefore" && !this.hit) {
        this.hit = true;
        throw new Error("Fixture commit acknowledgement unavailable");
      }
      await commit(connection);
      this.committed = true;
      if (this.fault === "commitAfter" && !this.hit) {
        this.hit = true;
        throw new Error("Fixture commit acknowledgement unavailable");
      }
    };
    driver.releaseConnection = async (connection) => {
      await release(connection);
      if (this.fault === "afterCommit" && this.committed && !this.hit) {
        this.hit = true;
        throw new Error("Fixture after commit");
      }
    };
    return driver;
  }
}

for (const reversing of [false, true]) {
  const name = reversing
    ? "localReversalCommitFaultsReportActualCertainty"
    : "localDepositCommitFaultsReportActualCertainty";
  bankCase(
    name,
    async (bank) => {
      const scene = reversing ? "reverseCash" : "depositCash";
      const agreement = reversing
        ? "cashReversalAgreement"
        : "cashDepositAgreement";
      const receiptTable = reversing ? "CASH_REVERSALS" : "CASH_DEPOSITS";
      const postings = reversing ? "CASH_REVERSAL_POSTINGS" : "CASH_POSTINGS";
      await bank.open();
      const schema = (
        await sql<{
          schema: string;
        }>`SELECT current_schema() AS schema`.execute(bank.test.db)
      ).rows[0].schema;
      for (const [point, certainty, committed] of [
        ["beforeCommit", "ROLLED_BACK", false],
        ["commitBefore", "UNKNOWN", false],
        ["commitAfter", "UNKNOWN", true],
        ["afterCommit", "COMMITTED", true],
      ] as const) {
        const suffix = point.toUpperCase();
        const owner = "ACCOUNT-" + suffix;
        const settlement = "CASH-" + suffix;
        await bank.call("openDepositAccount", {
          bankAccount: { accountNumber: owner },
          cashSettlementAccount: { accountNumber: settlement },
          depositAccount: { loanState: "NORMAL" },
          accountEligibility: { status: "ACTIVE", openedOn: 20261007 },
        });
        const facts = {
          depositAccount: { accountNumber: owner },
          accountEligibility: { accountNumber: owner },
          depositAccrualState: { accountNumber: owner },
          cashSettlementAccount: { accountNumber: settlement },
        };
        const payment = { ...deposit(100), ...facts };
        const original = reversing
          ? await bank.call("depositCash", payment)
          : undefined;
        const input = reversing
          ? {
              ...reversal(
                at(original, "cashDepositAgreement.depositNumber"),
                20261007,
              ),
              ...facts,
            }
          : payment;
        const dialect = new FaultDialect(schema, point);
        const db = new Kysely<Database>({ dialect });
        const count = async (table: typeof receiptTable | typeof postings) =>
          (await bank.test.db.selectFrom(table).selectAll().execute()).length;
        const beforeReceipts = await count(receiptTable);
        const beforePostings = await count(postings);
        try {
          const request = bindFixture(db, "bankdeposit", scene, input);
          if (point === "beforeCommit") {
            beforeCommit.service = reversing
              ? "bankdeposit.insertCashReversalAgreement"
              : "bankdeposit.insertCashDepositAgreement";
            beforeCommit.hit = false;
            await request.execute();
            expect(beforeCommit.hit).toBe(true);
          } else {
            await expect(request.execute()).rejects.toThrow("Fixture");
            expect(dialect.hit).toBe(true);
          }
          const handlingNumber = at(
            request.participants,
            "cashFailureRecord.handlingNumber",
          );
          expect(handlingNumber).toEqual(expect.any(String));
          const failure = await bank.call("readCashFailure", {
            cashFailureRecord: { handlingNumber },
          });
          equalFact(
            at(failure, "cashFailureRecord.handlingState"),
            point === "beforeCommit"
              ? "NOT_COMPLETED"
              : "RECONCILIATION_REQUIRED",
          );
          const info = agreement + ".resultInfo";
          equalFact(
            at(request.participants, info + ".failure.transactionOutcome"),
            certainty,
          );
          equalFact(
            at(request.participants, info + ".handled"),
            point === "beforeCommit",
          );
        } finally {
          beforeCommit.service = "";
          await db.destroy();
        }
        const balances = await bank.call("readDepositAccount", {
          ...deposit(100),
          ...facts,
        });
        const amount = reversing ? (committed ? 0 : 100) : committed ? 100 : 0;
        equalFact(at(balances, "depositAccount.interestBase"), amount);
        equalFact(at(balances, "cashSettlementAccount.balance"), -amount);
        expect(await count(receiptTable)).toBe(
          beforeReceipts + (committed ? 1 : 0),
        );
        expect(await count(postings)).toBe(
          beforePostings + (committed ? 8 : 0),
        );
      }
    },
    30_000,
  );
}
