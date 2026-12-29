import { PostgresDialect } from "kysely";
import { expect, test, vi } from "vitest";
import { databaseCase } from "./test/database-case";

const batch = { id: "B", lines: Array.from({ length: 21 }, () => ({ account: "A1", amount: 1 })) };

test("the declared REST status applies to a loop refusal", async () => {
  await databaseCase(async ({ address }) => {
    const response = await fetch(address + "/shelves/positive", {
      method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ lines: batch.lines }),
    });
    expect(await response.json()).toMatchObject({ code: "SCENARIO_LOOP_BOUND_EXCEEDED", status: 422 });
    expect(response.status).toBe(422);
  }, false, "shelves");
});

test("a failed rollback overrides the loop refusal on PostgreSQL", async () => {
  const createDriver = PostgresDialect.prototype.createDriver;
  const rollback = vi.fn().mockRejectedValue(new Error("rollback failed"));
  vi.spyOn(PostgresDialect.prototype, "createDriver").mockImplementation(function (this: PostgresDialect) {
    const driver = createDriver.call(this);
    const original = driver.rollbackTransaction.bind(driver);
    // Let PostgreSQL roll back, then lose the confirmation at the driver boundary.
    driver.rollbackTransaction = async (connection) => {
      await original(connection);
      await rollback();
    };
    return driver;
  });
  try {
    await databaseCase(async ({ address }) => {
      const response = await fetch(address + "/api/shelves.applyOrNote", {
        method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ batch }),
      });
      expect(rollback).toHaveBeenCalledTimes(1);
      expect(await response.json()).toMatchObject({ error: "SPP_OUTCOME_UNKNOWN" });
      expect(response.status).toBe(503);
    }, false, "shelves");
  } finally {
    vi.restoreAllMocks();
  }
});
