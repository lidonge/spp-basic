import { deleteCounter, findCounter, updateCounter } from "./src/repository";
import { outcomeUnknown } from "./src/infrastructure";
import { Rejection } from "./src/problem";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { Kysely, PostgresDialect, sql, type KyselyPlugin } from "kysely";
import { Pool } from "pg";
import { afterAll, beforeAll, expect, test } from "vitest";
import { readCounter, readEvent, readPick, readSlot, readTick } from "./src/model";
import type { Database } from "./src/repository";
import { Service } from "./src/service";

const schema = "retry_" + randomUUID().replaceAll("-", "");
const database = process.env.DATABASE_URL;
const disabled = process.env.SPP_RETRY_DISABLED === "true";
const admin = new Pool({ connectionString: database });
const db = new Kysely<Database>({
  dialect: new PostgresDialect({
    pool: new Pool({ connectionString: database, options: "-c search_path=" + schema }),
  }),
});
const service = new Service(db);

beforeAll(async () => {
  await admin.query("CREATE SCHEMA " + schema);
  await sql.raw(await readFile("schema.sql", "utf8")).execute(db);
});

afterAll(async () => {
  await db.destroy();
  await admin.query("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
  await admin.end();
});

function interfere(code: string, commits = 1, versionIncrement = 1) {
  const pending = new Set<object>();
  let reads = 0;
  const plugin: KyselyPlugin = {
    transformQuery({ node, queryId }) {
      // Interfere with the scenario read, excluding the single-key existence probe after a missed write.
      if (node.kind === "SelectQueryNode" && (node.selections?.length ?? 0) > 1 &&
          node.from?.froms.some((table) => table.kind === "TableNode" && table.table.identifier.name === "COUNTER"))
        pending.add(queryId);
      return node;
    },
    async transformResult({ queryId, result }) {
      if (pending.delete(queryId) && ++reads <= commits) {
        // Commit a competing write after the SELECT result, before the scenario sees it.
        await sql`UPDATE "COUNTER" SET "HITS" = "HITS" + 100, "VERSION" = "VERSION" + ${versionIncrement},
            spp_version = spp_version + 1 WHERE "CODE" = ${code}`.execute(db);
      }
      return result;
    },
  };
  return { executor: db.withPlugin(plugin), reads: () => reads };
}

async function open(code: string) {
  await service.open(readCounter({ code, open: true, hits: 0, version: 1 }), readTick({}));
}

async function counterState(code: string) {
  return db.selectFrom("COUNTER").select(["HITS", "VERSION"]).where("CODE", "=", code).executeTakeFirstOrThrow();
}

test("replays the step after a competing commit, including the earlier event write", async () => {
  const code = "event";
  await open(code);
  await service.raise(readEvent({ id: code, state: "NEW", version: 1 }), readTick({}));
  const interference = interfere(code);
  const counter = readCounter({ code });
  const event = readEvent({ id: code });
  const result = new Service(interference.executor).settleEvent(counter, readTick({ code, amount: 1 }), event);
  if (disabled) await expect(result).rejects.toMatchObject({ code: "PERSISTENCE_VERSION_CONFLICT" });
  else {
    const reply = await result;
    expect(reply.counter.hits.toString()).toBe("101");
    expect(reply.event.version.toString()).toBe("2");
  }
  expect(interference.reads()).toBe(disabled ? 1 : 2);
  expect(await counterState(code)).toEqual({ HITS: disabled ? "100" : "101", VERSION: disabled ? "2" : "3" });
  expect(await db.selectFrom("EVENT").select(["STATE", "VERSION"]).where("ID", "=", code).executeTakeFirstOrThrow())
    .toEqual(disabled ? { STATE: "NEW", VERSION: "1" } : { STATE: "HELD", VERSION: "2" });
});

test("a scenario loop commits each item once after replay", async () => {
  async function run(code: string, conflict: boolean) {
    await open(code);
    if (!conflict) {
      await sql`UPDATE "COUNTER" SET "HITS" = 100, "VERSION" = 2, spp_version = spp_version + 1
          WHERE "CODE" = ${code}`.execute(db);
    }
    const race = interfere(code, conflict ? 1 : 0);
    const events = [1, 2, 3].map(i => readEvent({ id: code + i, state: "NEW", version: i * 10 }));
    const call = new Service(race.executor).settleLoop(readCounter({ code }), readTick({ amount: 0 }), events);
    const stored = () => db.selectFrom("EVENT").select(["ID", "VERSION"])
      .where("ID", "like", code + "%").orderBy("ID").execute();
    if (conflict && disabled) {
      await expect(call).rejects.toMatchObject({ code: "PERSISTENCE_VERSION_CONFLICT" });
      expect(race.reads()).toBe(1);
      expect(await stored()).toEqual([]);
      expect(await counterState(code)).toEqual({ HITS: "100", VERSION: "2" });
      return;
    }
    const reply = await call;
    expect(race.reads()).toBe(conflict ? 2 : 1);
    expect(await stored()).toEqual([1, 2, 3].map(i => ({ ID: code + i, VERSION: String(i * 10 + 1) })));
    return {
      counter: await counterState(code),
      hits: String(reply.counter.hits),
      visited: String(reply.tick.amount),
      versions: reply.events.map(event => String(event.version)),
    };
  }
  const control = await run("loopControl", false);
  expect(control).toEqual({ counter: { HITS: "163", VERSION: "3" }, hits: "163", visited: "3", versions: ["11", "21", "31"] });
  const replay = await run("loopReplay", true);
  if (!disabled) expect(replay).toEqual(control);
});

test("the second versioned write inside the loop conflicts", async () => {
  const events = [1, 2, 3].map(i => readEvent({ id: "entry" + i }));
  for (const event of events)
    await service.raise(readEvent({ id: event.id, state: "NEW", version: 1 }), readTick({}));
  let reads = 0;
  const pending = new Set<object>();
  const executor = db.withPlugin({
    transformQuery({ node, queryId }) {
      if (node.kind === "SelectQueryNode" && (node.selections?.length ?? 0) > 1 &&
          node.from?.froms.some(table => table.kind === "TableNode" && table.table.identifier.name === "EVENT"))
        pending.add(queryId);
      return node;
    },
    async transformResult({ queryId, result }) {
      if (pending.delete(queryId) && ++reads === 3)
        await sql`UPDATE "EVENT" SET "VERSION" = 2, spp_version = spp_version + 1 WHERE "ID" = 'entry2'`.execute(db);
      return result;
    },
  });
  const call = new Service(executor).settleEntries(readTick({ amount: 0 }), events);
  if (disabled) await expect(call).rejects.toMatchObject({ code: "PERSISTENCE_VERSION_CONFLICT" });
  else {
    const reply = await call;
    expect(String(reply.tick.amount)).toBe("3");
    expect(reply.events.map(event => String(event.version))).toEqual(["2", "3", "2"]);
  }
  const stored = await db.selectFrom("EVENT").select(["STATE", "VERSION"])
    .where("ID", "like", "entry%").orderBy("ID").execute();
  expect(stored).toEqual((disabled ? ["1", "2", "1"] : ["2", "3", "2"])
    .map(VERSION => ({ STATE: disabled ? "NEW" : "HELD", VERSION })));
  expect(reads).toBe(disabled ? 3 : 6);
});

test("the budget bounds how many competing commits a step can replay", async () => {
  const code = "exhaustion";
  await open(code);
  const interference = interfere(code, 5, 0);
  const result = new Service(interference.executor).settleKeyed(readCounter({ code }), readTick({ code, amount: 1 }));
  await expect(result).rejects.toMatchObject({ code: "PERSISTENCE_VERSION_CONFLICT" });
  const attempts = disabled ? 1 : 4;
  expect(interference.reads()).toBe(attempts);
  expect(await counterState(code)).toEqual({ HITS: String(100 * attempts), VERSION: "1" });
});

test.skipIf(disabled)("a caller's active transaction owns the rollback", async () => {
  const code = "caller";
  await open(code);
  const interference = interfere(code);
  await expect(interference.executor.transaction().execute((trx) =>
    new Service(trx).settleKeyed(readCounter({ code }), readTick({ code, amount: 1 })),
  )).rejects.toMatchObject({ code: "PERSISTENCE_VERSION_CONFLICT" });
  expect(interference.reads()).toBe(1);
  expect(await counterState(code)).toEqual({ HITS: "100", VERSION: "2" });
});

test("reads and versioned writes inside a transaction support composite keys and collections", async () => {
  const codes = ["batch-a", "batch-b"];
  for (const code of codes) await open(code);
  const counters = codes.map((code) => readCounter({ code }));
  await service.settleBatchInside(counters, readTick({ amount: 1 }));
  for (const code of codes) expect(await counterState(code)).toEqual({ HITS: "1", VERSION: "2" });
  await service.settleInside(readCounter({ code: codes[0] }), readTick({ amount: 1 }));
  expect(await counterState(codes[0])).toEqual({ HITS: "2", VERSION: "3" });

  const code = "composite";
  await service.openSlot(readSlot({ code, open: true, hits: 0, version: 1 }), readPick({}));
  await service.settleSlot(readSlot({}), readPick({ code, amount: 1 }));
  await service.settleSlotKeyed(readSlot({ code, open: true }), readPick({ code, amount: 1 }));
  expect(await db.selectFrom("SLOT").select(["HITS", "VERSION"]).where("CODE", "=", code).executeTakeFirstOrThrow())
    .toEqual({ HITS: "2", VERSION: "3" });
});

test("an uncertain settlement is never retried as a version conflict", async () => {
  const failure = outcomeUnknown(new Rejection("PERSISTENCE_VERSION_CONFLICT"));
  const code = "uncertain";
  await open(code);
  let attempts = 0;
  const executor = db.withPlugin({
    transformQuery({ node }) { return node; },
    async transformResult({ result }) {
      if (++attempts === 1) throw failure;
      return result;
    },
  });
  await expect(new Service(executor).settleInside(readCounter({ code }), readTick({ code, amount: 1 })))
    .rejects.toBe(failure);
  expect(attempts).toBe(1);
  expect(await counterState(code)).toEqual({ HITS: "0", VERSION: "1" });
});

for (const write of [updateCounter, deleteCounter]) {
  test(write.name + " distinguishes a deleted row from a stale revision", async () => {
    for (const removed of [true, false]) {
      const code = write.name + removed;
      await open(code);
      await db.transaction().execute(async (trx) => {
        const counter = readCounter({ code });
        expect(await findCounter(trx, counter)).toBe(true);
        if (removed) await db.deleteFrom("COUNTER").where("CODE", "=", code).execute();
        else await sql`UPDATE "COUNTER" SET spp_version = spp_version + 1 WHERE "CODE" = ${code}`.execute(db);
        await expect(write(trx, counter)).rejects.toMatchObject({
          code: removed ? "PERSISTENCE_NOT_FOUND" : "PERSISTENCE_VERSION_CONFLICT",
        });
      });
    }
  });
}

test("startup refuses a legacy index and keeps the existing row revisions through the rename", async () => {
  const { createApp, openDatabase } = await import("./src/bootstrap");
  const legacy = schema + "_legacy";
  await admin.query("CREATE SCHEMA " + legacy);
  const previous = openDatabase(database!, legacy);
  try {
    await sql.raw(`
      CREATE TABLE "COUNTER" ("CODE" VARCHAR PRIMARY KEY, "OPEN" BOOLEAN, "VERSION" BIGINT,
          "HITS" BIGINT, spp_version BIGINT NOT NULL DEFAULT 0);
      CREATE INDEX "IDX_COUNTER_BYOPEN" ON "COUNTER" ("OPEN", "CODE");
      INSERT INTO "COUNTER" VALUES ('A', true, 2, 10, 7), ('B', true, 3, 15, 9);
    `).execute(previous);
    await expect(createApp(previous)).rejects.toThrow(/IDX_COUNTER_BYOPEN.*user-guide.md/);
    const layout = async () => (await sql`SELECT
      (SELECT count(*)::int FROM information_schema.columns WHERE table_schema=current_schema()
        AND table_name='COUNTER' AND lower(column_name)='spp_version') AS versions,
      (SELECT count(*)::int FROM pg_indexes WHERE schemaname=current_schema() AND tablename='COUNTER') AS indexes,
      array_agg(spp_version::text ORDER BY "CODE") AS revisions FROM "COUNTER"`.execute(previous)).rows[0];
    expect(await layout()).toEqual({ versions: 1, indexes: 2, revisions: ["7", "9"] });
    await sql`ALTER INDEX "IDX_COUNTER_BYOPEN" RENAME TO "COUNTER_BYOPEN"`.execute(previous);
    const app = await createApp(previous);
    try {
      const row = readCounter({ code: "A" });
      expect(await findCounter(previous, row)).toBe(true);
      await updateCounter(previous, row);
      expect(await layout()).toEqual({ versions: 1, indexes: 2, revisions: ["8", "9"] });
    } finally {
      await app.close();
    }
  } finally {
    await previous.destroy();
    await admin.query("DROP SCHEMA IF EXISTS " + legacy + " CASCADE");
  }
});
