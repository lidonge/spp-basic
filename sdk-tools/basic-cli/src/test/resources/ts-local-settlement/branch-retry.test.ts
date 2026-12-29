import { PostgresDriver, sql } from "kysely";
import { expect, test, vi } from "vitest";
import { databaseCase } from "./database-case";

test("the first commit inside a branch leaves durable evidence for retry", async () => {
  await databaseCase(async (t) => {
    await sql`INSERT INTO "ITEMS" ("CODE","UNITS") VALUES ('item',0)`.execute(t.db);
    const receive = () => fetch(t.address + "/api/orders.receive", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        cookie: "spp-client=12345678-1234-1234-1234-123456789012",
        "X-SPP-Request-Serial": "branch-1",
      },
      body: JSON.stringify({
        item: { code: "item" }, delivery: { reference: "invoice", units: 7, applyStock: true },
      }),
    });
    const commit = PostgresDriver.prototype.commitTransaction;
    const fault = vi.spyOn(PostgresDriver.prototype, "commitTransaction")
      .mockImplementationOnce(async function (this: PostgresDriver, connection) {
        await commit.call(this, connection);
        throw new Error("interrupted after the first commit");
      });
    const first = await receive().finally(() => fault.mockRestore());
    expect(first.status).toBe(503);
    expect(await first.json()).toMatchObject({ error: "SPP_OUTCOME_UNKNOWN" });
    const retry = await receive();
    const stock = await sql`SELECT "UNITS"::int AS units FROM "ITEMS"`.execute(t.db);
    expect(stock.rows).toEqual([{ units: 7 }]);
    expect((await sql`SELECT * FROM "DELIVERIES"`.execute(t.db)).rows).toHaveLength(0);
    expect(retry.status).toBe(400);
    expect(await retry.json()).toMatchObject({ error: "REQUEST_IN_PROGRESS" });
  }, false, "orders");
});
