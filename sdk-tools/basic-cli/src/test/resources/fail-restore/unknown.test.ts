import { expect, test } from "vitest";
import { outcomeUnknown } from "../src/infrastructure";
import { newResultInfo, transactionOutcome } from "../src/outcome";
import { Rejection } from "../src/problem";
import { databaseCase } from "./database-case";

test("a local rollback cannot resolve a previously uncertain settlement", async () => {
  await databaseCase(async ({ db }) => {
    const failure = outcomeUnknown(new Rejection("LIMIT_EXCEEDED"));
    const result = newResultInfo();
    await expect(transactionOutcome(db, [], result, async () => {
      throw failure;
    }, async () => {})).rejects.toBe(failure);
    expect(result.handled).toBe(false);
    expect(result.failure).toMatchObject({ transactionOutcome: "UNKNOWN", recoveryStatus: "RECOVERY_REQUIRED" });
  }, false, "shelves");
});

test("an uncertain disposition cannot turn into the original business rejection", async () => {
  await databaseCase(async ({ db }) => {
    const failure = outcomeUnknown(new Error("lost confirmation"));
    const result = newResultInfo();
    await expect(transactionOutcome(db, [], result, async () => {
      throw new Rejection("LIMIT_EXCEEDED");
    }, async () => { throw failure; })).rejects.toBe(failure);
    expect(result.handled).toBe(false);
    expect(result.failure?.recoveryStatus).toBe("RECOVERY_REQUIRED");
  }, false, "shelves");
});
