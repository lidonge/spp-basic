import { AsyncLocalStorage } from "node:async_hooks";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { Kysely, PostgresDialect, sql, type KyselyPlugin } from "kysely";
import { Pool } from "pg";
import { afterAll, beforeAll, expect, test, vi } from "vitest";
import { readAsk, readSink, readWallet } from "./src/model";
import { QuantumBoundRejection, Rejection } from "./src/problem";
import type { Database } from "./src/repository";
import { Service } from "./src/service";
import { Settlement } from "./src/settlement";

const schema = "bounded_draw_" + randomUUID().replaceAll("-", "");
const connectionString = process.env.DATABASE_URL;
const disabled = process.env.SPP_RETRY_DISABLED === "true";
const admin = new Pool({ connectionString });
const db = new Kysely<Database>({
  dialect: new PostgresDialect({
    pool: new Pool({ connectionString, options: "-c search_path=" + schema }),
  }),
});
const service = new Service(db);
// Marks the calls of the test that is running, so a draw left over from an earlier test cannot reach its spy.
const owner = new AsyncLocalStorage<string>();
// Eight draws contend for one wallet row and each takes about ten statements: ~9 s at load 80 on a shared host.
const contended = 60_000;

beforeAll(async () => {
  await admin.query("CREATE SCHEMA " + schema);
  await sql.raw(await readFile("schema.sql", "utf8")).execute(db);
});

afterAll(async () => {
  await db.destroy();
  await admin.query("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
  await admin.end();
});

function countReads(afterRead?: (attempt: number) => Promise<unknown>) {
  const pending = new Set<object>();
  let reads = 0;
  const plugin: KyselyPlugin = {
    transformQuery({ node, queryId }) {
      if (node.kind === "SelectQueryNode" && node.from?.froms.some((table) =>
        table.kind === "TableNode" && table.table.identifier.name === "WALLET")) {
        pending.add(queryId);
      }
      return node;
    },
    async transformResult({ queryId, result }) {
      if (pending.delete(queryId)) {
        reads++;
        await afterRead?.(reads);
      }
      return result;
    },
  };
  return { executor: db.withPlugin(plugin), reads: () => reads };
}

async function open(code: string, cash: number) {
  await service.openWallet(readWallet({ code, cash }), readAsk({}));
  await service.openSink(readSink({ code, label: code, cash: 0 }), readAsk({}));
}

function sweep(executor: Kysely<Database>, code: string) {
  return new Service(executor).sweep(readWallet({ code }), readSink({ code }), readAsk({}));
}

function spend(executor: Kysely<Database>, code: string, amount: number) {
  return new Service(executor).spend(readWallet({ code }), readSink({ code }), readAsk({ want: amount, amount }));
}

async function expectBalances(code: string, wallet: number, sink: number, transfers: number) {
  const storedWallet = await db.selectFrom("WALLET").select("CASH").where("CODE", "=", code).executeTakeFirstOrThrow();
  const storedSink = await db.selectFrom("SINK").select("CASH").where("CODE", "=", code).executeTakeFirstOrThrow();
  expect(Number(storedWallet.CASH)).toBe(wallet);
  expect(Number(storedSink.CASH)).toBe(sink);
  const { rows } = await sql<{ count: string; total: string }>`
    SELECT COUNT(*) AS count, COALESCE(SUM("AMOUNT"), 0) AS total FROM "SPP_TRANSFER_JOURNAL"
    WHERE "SOURCE_ATTRIBUTE" = 'Wallet.cash' AND "SOURCE_KEY" = ${code}
      AND "DESTINATION_ATTRIBUTE" = 'Sink.cash' AND "DESTINATION_KEY" = ${code}`.execute(db);
  expect(Number(rows[0].count)).toBe(transfers);
  expect(Number(rows[0].total)).toBe(sink);
}

test("a committed draw makes a sweep stale before settlement", async () => {
  const code = "sweep";
  await open(code, 50);
  const probe = countReads(async (attempt) => {
    // The competing draw commits after the SELECT, while the sweep still holds the old value.
    if (attempt === 1) await spend(db, code, 10);
  });
  const result = sweep(probe.executor, code);
  if (disabled) {
    await expect(result).rejects.toBeInstanceOf(QuantumBoundRejection);
    expect(probe.reads()).toBe(1);
    await expectBalances(code, 40, 10, 1);
  } else {
    const reply = await result;
    expect(reply.ask.amount.toString()).toBe("40");
    expect(probe.reads()).toBe(2);
    await expectBalances(code, 0, 50, 2);
  }
});

test("75 units admit 75 of 80 draws and only the rejected draws spend their budget", { timeout: contended }, async () => {
  const code = "draw";
  await open(code, 75);
  const probe = countReads();
  let accepted = 0;
  let rejected = 0;
  await Promise.all(Array.from({ length: 8 }, async () => {
    for (let round = 0; round < 10; round++) {
      try {
        await spend(probe.executor, code, 1);
        accepted++;
      } catch (error) {
        if (!(error instanceof QuantumBoundRejection)) throw error;
        rejected++;
      }
    }
  }));
  expect({ accepted, rejected }).toEqual({ accepted: 75, rejected: 5 });
  expect(probe.reads()).toBe(disabled ? 80 : 95);
  await expectBalances(code, 0, 75, 75);
});

test("an explicit check with the bound code runs once and rolls back the draw", async () => {
  const code = "explicit";
  await open(code, 75);
  const probe = countReads();
  const error = await new Service(probe.executor)
    .spendCapped(readWallet({ code }), readSink({ code }), readAsk({ want: 101, amount: 1 }))
    .catch((error: unknown) => error);
  expect(error).toBeInstanceOf(Rejection);
  expect(error).toMatchObject({ code: "QUANTUM_BOUND_REJECTED" });
  expect(error).not.toBeInstanceOf(QuantumBoundRejection);
  expect(probe.reads()).toBe(1);
  await expectBalances(code, 75, 0, 0);
});

test.skipIf(disabled)("exhaustion returns the last settlement rejection unchanged", async () => {
  const code = "exhaustion";
  await open(code, 50);
  const probe = countReads((attempt) => spend(db, code, attempt));
  const rejections: QuantumBoundRejection[] = [];
  const apply = Settlement.prototype.apply;
  const capture = vi.spyOn(Settlement.prototype, "apply").mockImplementation(async function (
    this: Settlement, constraints,
  ) {
    try {
      await apply.call(this, constraints);
    } catch (error) {
      if (error instanceof QuantumBoundRejection && owner.getStore() === code) rejections.push(error);
      throw error;
    }
  });
  try {
    const error = await owner.run(code, () => sweep(probe.executor, code)).catch((error: unknown) => error);
    expect(error).toMatchObject({ code: "QUANTUM_BOUND_REJECTED", details: { actualValue: "-4" } });
    expect(rejections).toHaveLength(4);
    expect(error).toBe(rejections[3]);
    expect(probe.reads()).toBe(4);
    await expectBalances(code, 40, 10, 4);
  } finally {
    capture.mockRestore();
  }
});

test.skipIf(disabled)("a caller's transaction owns the rollback after one attempt", async () => {
  const code = "caller";
  await open(code, 50);
  await open("caller-prior", 20);
  const probe = countReads(() => spend(db, code, 10));
  await expect(probe.executor.transaction().execute(async (trx) => {
    await trx.updateTable("SINK").set({ LABEL: "pending" }).where("CODE", "=", "caller-prior").execute();
    await sweep(trx, code);
  })).rejects.toBeInstanceOf(QuantumBoundRejection);
  expect(probe.reads()).toBe(1);
  const prior = await db.selectFrom("SINK").select("LABEL").where("CODE", "=", "caller-prior").executeTakeFirstOrThrow();
  expect(prior.LABEL).toBe("caller-prior");
  await expectBalances(code, 40, 10, 1);
});
