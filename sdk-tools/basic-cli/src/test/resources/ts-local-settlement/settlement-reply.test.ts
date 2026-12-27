import { PostgresDriver, sql } from "kysely";
import { expect, test, vi } from "vitest";
import { coordinateLocal } from "../src/requests";
import { classifyFailure } from "../src/infrastructure";
import { databaseCase } from "./database-case";

test("a failure releasing the committed connection does not invite another payment", async () => {
  await databaseCase(async (t) => {
    await sql`INSERT INTO "LEDGER_ACCOUNTS" VALUES ('from',20), ('via',0), ('to',0)`.execute(t.db);
    const pay = () => fetch(t.address + "/api/netting.payThroughTransit", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        cookie: "spp-client=12345678-1234-1234-1234-123456789012",
        "X-SPP-Request-Serial": "payment-1",
      },
      body: JSON.stringify({
        source: { accountCode: "from" }, transit: { accountCode: "via" },
        destination: { accountCode: "to" }, payment: { reference: "invoice", amount: 7 },
      }),
    });
    const release = PostgresDriver.prototype.releaseConnection;
    const fault = vi.spyOn(PostgresDriver.prototype, "releaseConnection")
      .mockImplementationOnce(async function (this: PostgresDriver, connection) {
        await release.call(this, connection);
        throw new Error("private release detail");
      });
    const first = await pay().finally(() => fault.mockRestore());
    const retry = await pay();
    expect(retry.status).toBe(200);
    const result = await retry.json();
    expect(result.replayed).toBe(true);
    expect(Number(result.participants.source.balance)).toBe(13);
    expect(Number(result.participants.destination.balance)).toBe(7);
    const balances = await sql<{ balance: number }>`SELECT "BALANCE"::int AS balance
      FROM "LEDGER_ACCOUNTS" ORDER BY "ACCOUNTCODE"`.execute(t.db);
    expect(balances.rows.map(row => row.balance)).toEqual([13, 7, 0]);
    await t.journal(2);
    const text = await first.text();
    expect(first.status, text).toBe(503);
    expect(JSON.parse(text)).toMatchObject({ error: "SPP_OUTCOME_UNKNOWN", retry: "same-request-key" });
    expect(text).not.toContain("private release detail");
  }, true, "netting");
});

test.each(["unlock", "receipt"])("a lost %s after a local commit preserves the payment", async (point) => {
  await databaseCase(async (t) => {
    await sql`INSERT INTO "LEDGER_ACCOUNTS" VALUES ('from',20), ('to',0)`.execute(t.db);
    const context = { caller: "client", serial: "payment-2", origin: "SERVICE" as const, replayed: false };
    const policy = { service: "netting.test", keys: [], facts: [], retentionMs: 86400000, windowMs: null };
    let payments = 0;
    const pay = () => coordinateLocal(t.db, context, policy, { amount: 7 }, value => value,
      (db, confirm) => db.transaction().execute(async trx => {
        payments++;
        await sql`UPDATE "LEDGER_ACCOUNTS" SET "BALANCE" = "BALANCE"
          + CASE WHEN "ACCOUNTCODE"='from' THEN -7 ELSE 7 END`.execute(trx);
        const result = { paid: 7 };
        await confirm(trx, point === "unlock" ? result : null);
        return result;
      }));
    const acquire = PostgresDriver.prototype.acquireConnection;
    let saves = 0;
    const fault = vi.spyOn(PostgresDriver.prototype, "acquireConnection")
      .mockImplementationOnce(async function (this: PostgresDriver) {
        const connection = await acquire.call(this);
        const execute = connection.executeQuery.bind(connection);
        const spy = vi.spyOn(connection, "executeQuery").mockImplementation(async query => {
          const result = await execute(query);
          if ((point === "unlock" && query.sql.includes("pg_advisory_unlock")) ||
              (point === "receipt" && query.sql.includes('INSERT INTO "SPP_REQUEST_OUTCOMES"') && ++saves === 2)) {
            spy.mockRestore();
            throw Object.assign(new Error("private cleanup detail"), { code: "ECONNRESET" });
          }
          return result;
        });
        return connection;
      });
    const first = await pay().then(() => undefined, error => classifyFailure(error)).finally(() => fault.mockRestore());
    expect(first?.code).toBe("SPP_OUTCOME_UNKNOWN");
    expect(await pay()).toEqual({ paid: 7 });
    expect(context.replayed).toBe(true);
    expect(payments).toBe(1);
    const balances = await sql<{ balance: number }>`SELECT "BALANCE"::int AS balance
      FROM "LEDGER_ACCOUNTS" ORDER BY "ACCOUNTCODE"`.execute(t.db);
    expect(balances.rows.map(row => row.balance)).toEqual([13, 7]);
  }, true, "netting");
});
