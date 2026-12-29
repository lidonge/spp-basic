import { randomUUID } from "node:crypto";
import { appendFileSync, mkdtempSync, readFileSync, rmSync, statSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { sql } from "kysely";
import { expect, test, vi } from "vitest";
import { createApp, databaseUrl, openDatabase } from "../src/bootstrap";
import { awaitInserts } from "../src/durable-inserts";
import { Service } from "../src/service";
import { readTicket, readOrder } from "../src/model";

test("acknowledge the log, replay in order and split duplicate batches", async () => {
  const directory = mkdtempSync(join(tmpdir(), "durable-"));
  const file = join(directory, "transfercase.issue.calls");
  vi.stubEnv("spp.async.dir", directory);
  vi.stubEnv("spp.async.batchMillis", "60000");
  const schema = "test_" + randomUUID().replaceAll("-", "");
  const db = openDatabase(databaseUrl(), schema);
  let app: Awaited<ReturnType<typeof createApp>> | undefined;
  try {
    await db.schema.createSchema(schema).execute();
    await sql.raw(readFileSync(new URL("../schema.sql", import.meta.url), "utf8")).execute(db);
    app = await createApp(db);
    await app.init();
    const service = app.get(Service);
    const issue = (code: string, title: string) =>
      service.register(readTicket({ code, title }), readOrder({}));
    const first = await issue("", "first");
    expect(first.ticket.code).toMatch(/^TK-/);
    expect(readFileSync(file).includes(Buffer.from(first.ticket.code!))).toBe(true);
    first.ticket.title = "changed";
    await issue(first.ticket.code!, "duplicate");
    await issue("B", "second");
    await issue("C", "third");
    expect(await db.selectFrom("TICKETS").selectAll().execute()).toHaveLength(0);
    await app.close();
    appendFileSync(file, Buffer.from([1, 2, 3]));

    app = await createApp(db);
    await app.init();
    await awaitInserts(db);
    const rows = await db.selectFrom("TICKETS").select(["TITLE", sql<string>`xmin::text`.as("tx")])
      .orderBy("TITLE").execute();
    expect(rows.map(row => row.TITLE)).toEqual(["first", "second", "third"]);
    expect(rows[1].tx).toBe(rows[2].tx);
    expect(statSync(file).size).toBe(0);
  } finally {
    await app?.close();
    await db.schema.dropSchema(schema).ifExists().cascade().execute();
    await db.destroy();
    vi.unstubAllEnvs();
    rmSync(directory, {recursive: true, force: true});
  }
});
