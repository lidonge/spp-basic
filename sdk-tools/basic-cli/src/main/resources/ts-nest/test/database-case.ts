import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { sql, type Kysely } from "kysely";
import { expect } from "vitest";
import { createApp, databaseUrl, openDatabase } from "../src/bootstrap";
import { decimal, DecimalValue } from "../src/decimal";
import type { Database } from "../src/repository";
import { preserveNumber } from "../src/wire";

const ddl = readFile(new URL("../schema.sql", import.meta.url), "utf8");

export async function databaseCase(run: (t: TestCase) => Promise<void>) {
  const schema = "spp_test_" + randomUUID().replaceAll("-", "");
  const admin = openDatabase(databaseUrl());
  const db = openDatabase(databaseUrl(), schema);
  let app: Awaited<ReturnType<typeof createApp>> | undefined;
  try {
    await admin.schema.createSchema(schema).execute();
    await sql.raw(await ddl).execute(db);
    app = await createApp(db, true);
    await app.listen(0, "127.0.0.1");
    await run(new TestCase(await app.getUrl(), db));
  } finally {
    try {
      await app?.close();
    } finally {
      await db.destroy();
      try {
        await admin.schema.dropSchema(schema).ifExists().cascade().execute();
      } finally {
        await admin.destroy();
      }
    }
  }
}

export class TestCase {
  private response?: { status: number; body: Record<string, unknown> };

  constructor(
    private readonly base: string,
    readonly db: Kysely<Database>,
  ) {}

  async request(route: string, payload: string) {
    const response = await fetch(this.base + "/api/" + route, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: payload,
    });
    this.response = {
      status: response.status,
      body: JSON.parse(await response.text(), preserveNumber),
    };
  }

  payload(json: string): unknown {
    return JSON.parse(json, preserveNumber);
  }

  accepted() {
    expect(this.response?.status, JSON.stringify(this.response?.body)).toBe(
      200,
    );
  }

  rejected(code?: string) {
    expect(this.response?.status, JSON.stringify(this.response?.body)).toBe(
      400,
    );
    if (code) expect(this.response?.body.error).toBe(code);
  }

  reply(path: string): unknown {
    let value = this.response?.body.participants;
    for (const part of path.split(".")) {
      if (typeof value !== "object" || value === null || !(part in value))
        throw new Error("Missing reply field at " + path);
      value = (value as Record<string, unknown>)[part];
    }
    return value;
  }

  async stored<T>(
    model: T,
    read: (db: Kysely<Database>, model: T) => Promise<boolean>,
    key: keyof T,
  ) {
    expect(await read(this.db, model), "Expected a persisted row").toBe(true);
    return model[key];
  }

  compare(actual: unknown, operator: string, expected: unknown) {
    let order: number | undefined;
    if (actual == null && expected === null) {
      order = 0;
    } else if (actual != null && DecimalValue.isDecimal(expected)) {
      if (
        DecimalValue.isDecimal(actual) ||
        typeof actual === "string" ||
        typeof actual === "number"
      ) {
        try {
          order = decimal(actual).cmp(expected);
        } catch {
          // An incompatible value has no numeric ordering.
        }
      }
    } else if (actual != null && expected !== null) {
      if (typeof expected !== "boolean" || typeof actual === "boolean") {
        order =
          String(actual) === String(expected)
            ? 0
            : String(actual) < String(expected)
              ? -1
              : 1;
      }
    }
    const matches = {
      "==": order === 0,
      "!=": order !== 0,
      "<": order !== undefined && order < 0,
      ">": order !== undefined && order > 0,
      "<=": order !== undefined && order <= 0,
      ">=": order !== undefined && order >= 0,
    };
    expect(
      matches[operator as keyof typeof matches],
      `${actual} ${operator} ${expected}`,
    ).toBe(true);
  }
}
