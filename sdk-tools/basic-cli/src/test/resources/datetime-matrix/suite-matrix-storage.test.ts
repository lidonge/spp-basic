import { sql } from "kysely";
import { expect, test } from "vitest";
import { inputInstant, wireFact } from "../src/datetimes";
import { readStoredJson } from "../src/wire";
import { databaseCase } from "./database-case";

const times = {
  at: "2026-12-10T09:00:00.125Z",
  zero: "2026-12-10T09:00:00.000Z",
  past: "1969-12-31T23:59:59.875Z",
  missing: null,
};

test("M13, M22: stored nested DateTime facts use canonical text", async () => {
  await databaseCase(async (t) => {
    const response = await fetch(t.address + "/api/matrix.keepArchive", {
      method: "POST", headers: { "content-type": "application/json" },
      body: JSON.stringify({ archive: { code: "sql", groups: [{ code: "g", inputs: [{ code: "i", ...times }] }] } }),
    });
    expect(response.status, await response.text()).toBe(200);

    const result = await sql<{ facts: string }>`
      select "GROUPS" as facts from "MATRIX_ARCHIVES" where "CODE" = 'sql'
    `.execute(t.db);
    const raw = JSON.parse(result.rows[0].facts)[0].inputs[0];
    expect(raw).toMatchObject(times);

    const decoded = readStoredJson(result.rows[0].facts, (value) => {
      const input = (value as { inputs: Record<string, unknown>[] }[])[0].inputs[0];
      return Object.fromEntries(Object.keys(times).map((field) => [field, inputInstant(input[field])]));
    });
    expect(wireFact(decoded)).toEqual(times);
  }, false, "matrix");
});
