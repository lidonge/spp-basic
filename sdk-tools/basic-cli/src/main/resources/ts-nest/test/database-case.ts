import { testControllers } from "./controllers";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import { sql, type Kysely } from "kysely";
import { expect } from "vitest";
import { createApp, databaseUrl, openDatabase } from "../src/bootstrap";
import { decimal, DecimalValue, type Decimal } from "../src/decimal";
import type { Database } from "../src/repository";
import { inputAt, preserveNumber, projectReply } from "../src/wire";
import { Rejection } from "../src/problem";
import { withProviderFakes } from "../src/provider-fakes";

const ddl = readFile(new URL("../schema.sql", import.meta.url), "utf8");

export async function databaseCase(
  run: (t: TestCase) => Promise<void>,
  hasJournal: boolean,
  domain: string,
) {
  const schema = "spp_test_" + randomUUID().replaceAll("-", "");
  const admin = openDatabase(databaseUrl());
  const db = openDatabase(databaseUrl(), schema);
  let app: Awaited<ReturnType<typeof createApp>> | undefined;
  try {
    await admin.schema.createSchema(schema).execute();
    await sql.raw(await ddl).execute(db);
    app = await createApp(
      db,
      true,
      testControllers,
      process.env.SPP_WEB_ASSET_DIRECTORY,
    );
    const outcomes = new Map<string, unknown>();
    app.use((_req: unknown, _res: unknown, next: () => void) =>
      withProviderFakes(domain, outcomes, next),
    );
    await app.listen(0, "127.0.0.1");
    await run(new TestCase(await app.getUrl(), db, hasJournal, outcomes));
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
  private journalStart = "0";
  private language?: string;
  private response?: {
    status: number;
    body: Record<string, unknown>;
    projected: boolean;
  };

  constructor(
    readonly address: string,
    readonly db: Kysely<Database>,
    private readonly hasJournal: boolean,
    private readonly outcomes: Map<string, unknown>,
  ) {}

  fake(service: string, response: unknown) {
    this.outcomes.set(service, response);
  }

  async request(route: string, payload: string) {
    const body = payload.includes('"$sppPreviousReply"')
      ? JSON.stringify(this.payload(payload))
      : payload;
    await this.send("POST", "/api/" + route, body, false);
  }

  async requestProjected(
    method: string,
    path: string,
    payload: string,
    bindings: ReadonlyArray<readonly [string, string, string, string]>,
  ) {
    const inputs = this.payload(payload);
    const query = new URLSearchParams();
    const fields: Array<readonly [string[], unknown]> = [];
    for (const [kind, name, participant, property] of bindings) {
      const value = inputAt(inputs, [participant, property]);
      if (value == null) continue;
      if (kind === "path")
        path = path.replace(
          "{" + name + "}",
          encodeURIComponent(String(value)),
        );
      if (kind === "query") query.set(name, String(value));
      if (kind === "body") fields.push([name.split("."), value]);
    }
    if (query.size) path += "?" + query.toString();
    const body =
      method === "GET" || method === "DELETE"
        ? undefined
        : JSON.stringify(projectReply(fields));
    await this.send(method, path, body, true);
  }

  private async send(
    method: string,
    path: string,
    body: string | undefined,
    projected: boolean,
  ) {
    if (this.hasJournal) {
      const result = await sql<{ id: string }>`
        SELECT COALESCE(MAX("ID"), 0) AS id FROM "SPP_TRANSFER_JOURNAL"
      `.execute(this.db);
      this.journalStart = result.rows[0].id;
    }
    const headers = new Headers();
    if (body !== undefined) headers.set("content-type", "application/json");
    if (this.language) headers.set("accept-language", this.language);
    const response = await fetch(this.address + path, {
      method,
      headers,
      body,
    });
    this.response = {
      status: response.status,
      body: JSON.parse(await response.text(), preserveNumber),
      projected,
    };
  }

  payload(json: string): unknown {
    return JSON.parse(
      json,
      (key: string, value: unknown, context?: { source?: string }) => {
        const previous = inputAt(value, ["$sppPreviousReply"]);
        return typeof previous === "string"
          ? this.reply(previous)
          : preserveNumber(key, value, context);
      },
    );
  }

  locale(value: string) {
    this.language = value;
  }

  private moves?: ReadonlyArray<{
    source: string;
    sourceKey: string;
    destination: string;
    destinationKey: string;
    amount: Decimal;
  }>;

  async unit(invoke: () => Promise<unknown> | unknown) {
    try {
      const result = await invoke();
      if (Array.isArray(result)) this.moves = result;
      this.response = { status: 200, body: {}, projected: false };
    } catch (error) {
      if (!(error instanceof Rejection)) throw error;
      this.response = {
        status: 400,
        body: { code: error.code },
        projected: false,
      };
    }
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
    if (code)
      expect(this.response?.body.error ?? this.response?.body.code).toBe(code);
  }

  async journal(expected: number) {
    let count = 0;
    if (this.hasJournal) {
      const result = await sql<{ count: string }>`
        SELECT COUNT(*) AS count FROM "SPP_TRANSFER_JOURNAL" WHERE "ID" > ${this.journalStart}
      `.execute(this.db);
      count = Number(result.rows[0].count);
    }
    expect(count).toBe(expected);
  }

  async transfer(
    source: string,
    sourceKey: string,
    destination: string,
    destinationKey: string,
    amount: Decimal,
  ) {
    if (this.moves) {
      expect(
        this.moves.some(
          (move) =>
            move.source === source &&
            move.sourceKey === sourceKey &&
            move.destination === destination &&
            move.destinationKey === destinationKey &&
            amount.eq(move.amount),
        ),
        "Expected a planned transfer",
      ).toBe(true);
      return;
    }
    const result = await sql<{ amount: string }>`
      SELECT "AMOUNT" AS amount FROM "SPP_TRANSFER_JOURNAL"
      WHERE "ID" > ${this.journalStart}
        AND "SOURCE_ATTRIBUTE" = ${source} AND "SOURCE_KEY" = ${sourceKey}
        AND "DESTINATION_ATTRIBUTE" = ${destination} AND "DESTINATION_KEY" = ${destinationKey}
    `.execute(this.db);
    expect(
      result.rows.some((row) => amount.eq(row.amount)),
      "Expected a committed transfer",
    ).toBe(true);
  }

  reply(path: string): unknown {
    let value: unknown = this.response?.projected
      ? this.response.body
      : this.response?.body.participants;
    if (!path) return value;
    for (const part of path.replace(/\[(\d+)\]/g, ".$1").split(".")) {
      if (part === "size" && Array.isArray(value)) value = value.length;
      else value = inputAt(value, [part]);
      if (value === undefined)
        throw new Error("Missing reply field at " + path);
    }
    return value;
  }

  /** A field of a unit-test participant after the rule ran: names match ignoring case, `size` counts a collection. */
  participant(value: unknown, path: string): unknown {
    for (const part of path.replace(/\[(\d+)\]/g, ".$1").split(".")) {
      if (value === null) return null; // a participant not set on the path reads as null
      if (Array.isArray(value)) {
        if (/^\d+$/.test(part) && Number(part) >= value.length) return null;
        value = part === "size" ? value.length : value[Number(part)];
      } else if (value !== null && typeof value === "object") {
        const name = Object.keys(value).find(
          (key) => key.toLowerCase() === part.toLowerCase(),
        );
        value = name === undefined ? undefined : (value as Record<string, unknown>)[name];
      } else value = undefined;
      if (value === undefined)
        throw new Error("Missing participant field at " + path);
    }
    return value;
  }

  async stored<T>(
    model: T,
    read: (db: Kysely<Database>, model: T) => Promise<boolean>,
    key: string,
  ) {
    expect(await read(this.db, model), "Expected a persisted row").toBe(true);
    return inputAt(model, key.split("."));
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
