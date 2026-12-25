import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { Kysely, PostgresDialect, sql } from "kysely";
import { Pool } from "pg";
import { afterAll, beforeAll, expect, test } from "vitest";
import { readReceipt, readReceiptAction, readReceiptCount, readReceiptFilter } from "./src/model";
import type { Database } from "./src/repository";
import { Service } from "./src/service";

const schema = "receipt_" + randomUUID().replaceAll("-", "");
const connectionString = process.env.DATABASE_URL;
const admin = new Pool({ connectionString });
const db = new Kysely<Database>({
  dialect: new PostgresDialect({
    pool: new Pool({ connectionString, options: "-c search_path=" + schema }),
  }),
});
const service = new Service(db);
const action = readReceiptAction({});

beforeAll(async () => {
  await admin.query("CREATE SCHEMA " + schema);
  await sql.raw(await readFile("schema.sql", "utf8")).execute(db);
});

afterAll(async () => {
  await db.destroy();
  await admin.query("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
  await admin.end();
});

function counts(codes: string[]) {
  return db.selectFrom("RECEIPT").select(["CODE", "COPIES"])
    .where("CODE", "in", codes).orderBy("CODE").execute();
}

test("explicit insert numbers blank keys and preserves supplied keys", async () => {
  const blank = readReceipt({ code: " ", copies: 1 });
  await service.create(blank, action);
  expect(blank.code).toMatch(/^RC-[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  const supplied = readReceipt({ code: "manual", copies: 2 });
  await service.create(supplied, action);
  expect(supplied.code).toBe("manual");
  expect(await counts([blank.code!, supplied.code!])).toHaveLength(2);
});

test("unversioned arrays apply upsert, insert-if-absent and delete to each row", async () => {
  const a = (copies: number) => readReceipt({ code: "a", copies });
  const b = (copies: number) => readReceipt({ code: "b", copies });
  const c = (copies: number) => readReceipt({ code: "c", copies });
  await service.save([a(1), b(2)], action);
  await service.ensure([a(20), c(3)], action);
  expect(await counts(["a", "b", "c"])).toEqual([
    { CODE: "a", COPIES: "1" }, { CODE: "b", COPIES: "2" }, { CODE: "c", COPIES: "3" },
  ]);
  await service.save([a(4), b(5)], action);
  await expect(service.remove([a(0), readReceipt({ code: "missing" })], action))
    .rejects.toMatchObject({ code: "PERSISTENCE_NOT_FOUND" });
  expect(await counts(["a", "b"])).toEqual([{ CODE: "a", COPIES: "4" }, { CODE: "b", COPIES: "5" }]);
  await service.remove([a(0), b(0)], action);
  expect(await counts(["a", "b", "c"])).toEqual([{ CODE: "c", COPIES: "3" }]);
  const matching = await service.countMatching(readReceiptFilter({ code: "c" }), readReceiptCount({}));
  expect(matching.tally.quantity?.toString()).toBe("1");
  const absent = await service.countMatching(readReceiptFilter({ code: "missing" }), readReceiptCount({}));
  expect(absent.tally.quantity?.toString()).toBe("0");
  await service.save([], action);
  await expect(service.save([a(1), readReceipt({ copies: 1 })], action))
    .rejects.toMatchObject({ code: "PERSISTENCE_MISSING_KEY" });
  expect(await counts(["a"])).toEqual([]);
});
