import { readFileSync } from "node:fs";
import { Controller, NotFoundException, Post } from "@nestjs/common";
import { Kysely, PostgresDialect, sql } from "kysely";
import { Pool } from "pg";
import { afterEach, expect, test, vi } from "vitest";
import { createApp, databaseUrl, openDatabase } from "./src/bootstrap";
import { classifyFailure, confirmingOutcomes, outcomeUnknown } from "./src/infrastructure";
import { CheckRejection, Rejection } from "./src/problem";
import { databaseCase } from "./test/database-case";

// Infrastructure failures and unknown outcomes answer 503, as on the native target. failure-vectors.json holds what
// the native target answers for the shared failures (measured by running its classifier); the failures are built here
// in the shape a Node driver throws them: a network error code, a PostgreSQL SQLSTATE.

const native: Record<string, string> = JSON.parse(readFileSync(new URL("./failure-vectors.json", import.meta.url), "utf8"));

function coded(message: string, code: string, cause?: unknown) {
  return Object.assign(new Error(message, cause === undefined ? undefined : { cause }), { code });
}

const shared: Record<string, () => unknown> = {
  "state-08001": () => new Error("x", { cause: coded("connection to db.internal refused", "08001") }),
  "state-53300": () => coded("sorry, too many clients already", "53300"),
  "state-57P01": () => coded("terminating connection due to administrator command", "57P01"),
  "state-40001": () => coded("could not serialize access", "40001"),
  "state-23505": () => new Error("x", { cause: coded("duplicate key value", "23505") }),
  "state-x08y1": () => coded("an SQLSTATE that only contains 08", "X08Y1"),
  "io-refused": () => new Error("x", { cause: coded("connect ECONNREFUSED 127.0.0.1:5432", "ECONNREFUSED") }),
  "io-reset": () => coded("read ECONNRESET", "ECONNRESET"),
  timeout: () => coded("connect ETIMEDOUT", "ETIMEDOUT"),
  "illegal-argument": () => new TypeError("x"),
  "illegal-state": () => new Error("SOME_CODE"),
  cycle: () => {
    const a = new Error("a");
    const b = new Error("b", { cause: a });
    a.cause = b;
    return a;
  },
  "cycle-infra": () => {
    const c = new Error("c");
    c.cause = coded("connection refused", "08001", c);
    return c;
  },
};

let thrown: unknown;

// Decorated by hand: the test files are not compiled with the project's decorator settings.
class Probe {
  rest() {
    throw thrown;
  }

  envelope() {
    throw thrown;
  }
}
Post("probe")(Probe.prototype, "rest", Object.getOwnPropertyDescriptor(Probe.prototype, "rest")!);
Post("api/probe")(Probe.prototype, "envelope", Object.getOwnPropertyDescriptor(Probe.prototype, "envelope")!);
Controller()(Probe);

async function probeApp(run: (address: string) => Promise<void>) {
  const db = openDatabase(databaseUrl());
  const app = await createApp(db, true, [Probe]);
  try {
    await app.listen(0, "127.0.0.1");
    await run(await app.getUrl());
  } finally {
    await app.close();
    await db.destroy();
  }
}

async function post(address: string, path: string, body = "{}") {
  const reply = await fetch(address + path, { method: "POST", headers: { "content-type": "application/json" }, body });
  return { status: reply.status, type: reply.headers.get("content-type") ?? "", retryAfter: reply.headers.get("retry-after"), text: await reply.text() };
}

// The codes and class names of the chain: the only values a 503 detail may take.
function names(failure: unknown) {
  const out = new Set<string>();
  const pending = [failure];
  const seen = new Set<unknown>();
  while (pending.length) {
    const at = pending.shift() as { code?: unknown; cause?: unknown; constructor?: { name: string } } | undefined;
    if (typeof at !== "object" || at === null || seen.has(at)) continue;
    seen.add(at);
    if (typeof at.code === "string") out.add(at.code);
    if (at.constructor) out.add(at.constructor.name);
    pending.push(at.cause);
    if (at instanceof AggregateError) pending.push(...at.errors);
  }
  return out;
}

type Reply = Awaited<ReturnType<typeof post>>;

function assertUnavailable(reply: Reply, path: string, failure: unknown, code: string, detail?: string) {
  expect(reply.status, `${path} ${reply.text}`).toBe(503);
  expect(reply.retryAfter).toBe("1");
  const body = JSON.parse(reply.text);
  expect(body.retry).toBe("same-request-key");
  if (detail === undefined) expect([...names(failure)], reply.text).toContain(body.detail);
  else expect(body.detail).toBe(detail);
  if (path.startsWith("/api/")) {
    expect(reply.type).toContain("application/json");
    expect(Object.keys(body).sort()).toEqual(["detail", "error", "retry"]);
    expect(body.error).toBe(code);
  } else {
    expect(reply.type).toContain("application/problem+json");
    expect(Object.keys(body).sort()).toEqual(["code", "detail", "instance", "retry", "status", "title", "type"]);
    expect(body).toMatchObject({ code, status: 503, title: "Service unavailable", instance: path });
  }
}

async function expectKind(address: string, kind: string, build: () => unknown) {
  for (const path of ["/probe", "/api/probe"]) {
    const failure = build();
    thrown = failure;
    const reply = await post(address, path);
    if (kind === "UNKNOWN") assertUnavailable(reply, path, failure, "SPP_OUTCOME_UNKNOWN");
    else if (kind === "INFRA") assertUnavailable(reply, path, failure, "SPP_INFRA_UNAVAILABLE");
    else {
      expect(reply.status, `${path} ${reply.text}`).toBe(500);
      expect(JSON.parse(reply.text)).toEqual({ error: "INTERNAL_ERROR" });
      expect(reply.retryAfter).toBeNull();
    }
  }
}

afterEach(() => vi.restoreAllMocks());

test("every shared failure answers as the native target", async () => {
  expect(Object.keys(shared).filter((name) => !(name in native))).toEqual([]);
  expect(Object.keys(shared).length).toBeGreaterThanOrEqual(12);
  await probeApp(async (address) => {
    for (const [name, build] of Object.entries(shared)) {
      try {
        await expectKind(address, native[name], build);
      } catch (failure) {
        throw new Error(`${name} (native ${native[name]}): ${(failure as Error).message}`);
      }
    }
  });
});

test("node and pool failures without a native counterpart", async () => {
  await probeApp(async (address) => {
    // a host name with several addresses: one refused connection per address
    await expectKind(address, "INFRA", () => new AggregateError([coded("connect ECONNREFUSED ::1:5432", "ECONNREFUSED"),
      coded("connect ECONNREFUSED 127.0.0.1:5432", "ECONNREFUSED")], "connect failed"));
    // the pool gives up waiting for a connection: a plain Error without a code, not recognised
    await expectKind(address, "NONE", () => new Error("timeout exceeded when trying to connect"));
  });
});

test("an outcome recorded unknown wins, also over an infrastructure code", async () => {
  await probeApp(async (address) => {
    await expectKind(address, "UNKNOWN", () => outcomeUnknown(new Error("x")));
    await expectKind(address, "UNKNOWN", () => new Error("wrapped", { cause: outcomeUnknown(coded("connection lost", "08006")) }));
    await expectKind(address, "UNKNOWN", () => outcomeUnknown(new Error("x", { cause: coded("read ECONNRESET", "ECONNRESET") })));
    const detailed = outcomeUnknown(new Error("x"), "k-1");
    thrown = detailed;
    assertUnavailable(await post(address, "/probe"), "/probe", detailed, "SPP_OUTCOME_UNKNOWN", "k-1");
    expect(classifyFailure(new Error("plain"))).toBeUndefined();
  });
});

// A transaction whose outcome is unknown (the work may have been applied) answers 503 whatever failed it, also a
// business rejection raised after the work: the rejection filters must not answer it 4xx. The transaction boundary
// records it (outcome.ts, generated with a fail handler); here the recorded rejection goes through both filters.
test("a rejection in a transaction whose outcome is unknown answers 503 on both routes", async () => {
  await probeApp(async (address) => {
    for (const path of ["/probe", "/api/probe"]) {
      thrown = outcomeUnknown(new Rejection("LIMIT_EXCEEDED"));
      assertUnavailable(await post(address, path), path, thrown, "SPP_OUTCOME_UNKNOWN", "LIMIT_EXCEEDED");
      thrown = new Rejection("LIMIT_EXCEEDED");
      expect((await post(address, path)).status).toBe(400);
    }
  });
});

test("business rejections and http exceptions keep their own answers", async () => {
  // never unavailable, whatever their causes or codes
  expect(classifyFailure(Object.assign(new Rejection("LIMIT_EXCEEDED"), { cause: coded("connection refused", "08001") }))).toBeUndefined();
  expect(classifyFailure(new Error("x", { cause: new Rejection("08006") }))).toBeUndefined();
  expect(classifyFailure(new NotFoundException())).toBeUndefined();
  await probeApp(async (address) => {
    for (const path of ["/probe", "/api/probe"]) {
      thrown = Object.assign(new Rejection("LIMIT_EXCEEDED"), { cause: coded("connection refused", "08001") });
      const rejected = await post(address, path);
      expect(rejected.status, rejected.text).toBe(400);
      expect(rejected.type).toContain("application/problem+json");
      expect(JSON.parse(rejected.text)).toEqual({ type: "about:blank", title: "Business rejection", status: 400, detail: "LIMIT_EXCEEDED", instance: path, code: "LIMIT_EXCEEDED" });
      thrown = new NotFoundException();
      const missing = await post(address, path);
      expect(missing.status).toBe(404);
      expect(JSON.parse(missing.text)).toEqual({ statusCode: 404, message: "Not Found" });
    }
    const unknownPath = await post(address, "/nowhere");
    expect(unknownPath.status).toBe(404);
  });
});

test("documented rejections keep their codes and internal errors stay in the log", async () => {
  const log = vi.spyOn(console, "error").mockImplementation(() => {});
  await probeApp(async (address) => {
    for (const path of ["/probe", "/api/probe"]) {
      for (const code of ["PERSISTENCE_VERSION_CONFLICT", "PERSISTENCE_NOT_FOUND",
        "LOCAL_COLLECTION_IDENTITY_DUPLICATE", "MEMBER_KEY_CHANGED", "MEMBER_OWNER_TOO_LONG",
        "PARTICIPANT_APPEND_REQUIRES_VALUES", "PERSISTENCE_MISSING_KEY", "PERSISTENCE_MISSING_TARGET",
        "PERSISTENCE_VERSION_REQUIRED", "QUERY_PARTICIPANT_INSTANCE_REQUIRED", "QUERY_PARTICIPANT_OWNER_REQUIRED",
        "REPOSITORY_SCALAR_QUERY_AMBIGUOUS", "REQUEST_SERIAL_NUMBER_REQUIRED",
        "QUANTUM_TRANSFER_INVALID_AMOUNT", "QUANTUM_AMOUNT_ARITHMETIC", "LIMIT_EXCEEDED"]) {
        thrown = new Rejection(code);
        const reply = await post(address, path);
        expect(reply.status, reply.text).toBe(400);
        expect(JSON.parse(reply.text).code).toBe(code);
      }
      for (const code of ["LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE", "MEMBER_SHARED_WITHOUT_GLOBAL_KEY",
        "MEMBER_TRANSACTION_REQUIRED", "PERSISTENCE_READ_REVISION_REQUIRED"]) {
        thrown = new Rejection(code);
        const failure = await post(address, path);
        expect(failure.status, failure.text).toBe(500);
        expect(JSON.parse(failure.text)).toEqual({ error: "INTERNAL_ERROR" });
        thrown = outcomeUnknown(new Rejection(code));
        assertUnavailable(await post(address, path), path, thrown, "SPP_OUTCOME_UNKNOWN");
        thrown = new CheckRejection(code);
        expect((await post(address, path)).status).toBe(400);
      }
      thrown = new Error("SPP_REQUEST_ALREADY_COMPLETED: private receipt");
      const completed = await post(address, path);
      expect(completed.status, completed.text).toBe(400);
      expect(JSON.parse(completed.text)).toEqual({ error: "SPP_REQUEST_ALREADY_COMPLETED" });
      thrown = new Error("SPP_REQUEST_ALREADY_COMPLETED_OTHER: private receipt");
      const internal = await post(address, path);
      expect(internal.status).toBe(500);
      expect(JSON.parse(internal.text)).toEqual({ error: "INTERNAL_ERROR" });
      expect(log.mock.calls.flat()).toContain(thrown);
    }
  });
});

test("one warn line per answered request", async () => {
  const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
  await probeApp(async (address) => {
    thrown = new Error("x", { cause: coded("connection to db.internal refused", "08001") });
    await post(address, "/probe");
    expect(warn).toHaveBeenCalledTimes(1);
    const line = String(warn.mock.calls[0][0]);
    expect(line).toContain("SPP_INFRA_UNAVAILABLE");
    expect(line).not.toContain("db.internal");
    thrown = new Error("SOME_CODE");
    await post(address, "/probe");
    expect(warn).toHaveBeenCalledTimes(1);
  });
});

// A constraint trigger checked at COMMIT fails the commit itself with a connection-class SQLSTATE, the way a connection
// lost during the commit call does; the same failure raised by the statement is rolled back and stays infrastructure.
async function faultTriggers(db: Parameters<Parameters<typeof databaseCase>[0]>[0]["db"]) {
  await sql.raw(`
    CREATE FUNCTION spp_test_fault() RETURNS trigger LANGUAGE plpgsql AS $$
    BEGIN
      IF NEW."MODE" = 'internal' THEN
        RAISE EXCEPTION 'private database detail';
      END IF;
      IF NEW."MODE" IN ('commitfail', 'statementfail') THEN
        RAISE EXCEPTION 'I/O error talking to db.internal' USING ERRCODE = '08006';
      END IF;
      RETURN NEW;
    END $$;
    CREATE CONSTRAINT TRIGGER spp_test_commit_fault AFTER INSERT ON "ROWS" DEFERRABLE INITIALLY DEFERRED
      FOR EACH ROW WHEN (NEW."MODE" = 'commitfail') EXECUTE FUNCTION spp_test_fault();
    CREATE TRIGGER spp_test_statement_fault AFTER INSERT ON "ROWS"
      FOR EACH ROW WHEN (NEW."MODE" IN ('statementfail', 'internal')) EXECUTE FUNCTION spp_test_fault();
  `).execute(db);
}

test("a commit PostgreSQL failed is an unknown outcome; the same failure in a statement is infrastructure", async () => {
  await databaseCase(
    async (t) => {
      await faultTriggers(t.db);
      let serial = 0;
      const row = (mode: string) => JSON.stringify({ row: { code: "f" + serial++, mode } });
      for (const path of ["/rows", "/api/limits.open"]) {
        const commit = await post(t.address, path, row("commitfail"));
        assertUnavailable(commit, path, coded("x", "08006"), "SPP_OUTCOME_UNKNOWN", "08006");
        expect(commit.text).not.toContain("db.internal");
        const statement = await post(t.address, path, row("statementfail"));
        assertUnavailable(statement, path, coded("x", "08006"), "SPP_INFRA_UNAVAILABLE", "08006");
        const internal = await post(t.address, path, row("internal"));
        expect(internal.status).toBe(500);
        expect(JSON.parse(internal.text)).toEqual({ error: "INTERNAL_ERROR" });
        expect(internal.retryAfter).toBeNull();
        const plain = await post(t.address, path, row("plain"));
        expect(plain.status, plain.text).toBeLessThan(300);
      }
      const limit = await post(t.address, "/api/limits.open", row("limit"));
      expect(limit.status, limit.text).toBe(400);
      expect(JSON.parse(limit.text).error).toBe("LIMIT_EXCEEDED");
    },
    false,
    "limits",
  );
});

test("generated envelope rejections keep their code", async () => {
  const cases: Array<[string, unknown, string]> = JSON.parse(
    readFileSync(new URL("./envelope-requests.json", import.meta.url), "utf8"),
  );
  await databaseCase(async (t) => {
    for (const [path, request, code] of cases) {
      const reply = await post(t.address, path, JSON.stringify(request));
      console.log(`MATRIX|ts|${path}|${code}|${reply.status}|${reply.text}`);
      expect.soft(reply.status, reply.text).toBe(400);
      expect.soft(JSON.parse(reply.text).error).toBe(code);
    }
    expect((await sql`SELECT * FROM "ROWS"`.execute(t.db)).rows).toHaveLength(0);
    const skipped = await post(t.address, "/api/limits.guarded", JSON.stringify({ row: { code: "skip", mode: "skip" } }));
    expect(skipped.status, skipped.text).toBe(200);
    expect((await sql`SELECT "CODE" FROM "ROWS"`.execute(t.db)).rows).toEqual([{ CODE: "skip" }]);
  }, false, "limits");
});

test("request decimals use the effective type", async () => {
  type Request = { row?: { code: string }; code?: string };
  type DecimalValue = string | null | (number | null)[] | { echo: string; stored: string };
  const cases: Array<[Request, string | Record<string, DecimalValue>, string?]> = JSON.parse(
    readFileSync(new URL("./decimal-requests.json", import.meta.url), "utf8"),
  );
  await databaseCase(async (t) => {
    for (const [request, expected, path = "/api/limits.open"] of cases) {
      const reply = await post(t.address, path, JSON.stringify(request));
      const code = request.row?.code ?? request.code;
      console.log(`MATRIX|ts|decimal|${code}|${reply.status}|${reply.text}`);
      const body = JSON.parse(reply.text);
      const { rows } = await sql<Record<string, string | null>>`
        SELECT * FROM "ROWS" WHERE "CODE" = ${code}`.execute(t.db);
      if (typeof expected === "string") {
        expect.soft(reply.status, code).toBe(400);
        expect.soft(request.row ? body.error : body.code, code).toBe(expected);
        expect.soft(body.participants, code).toBeUndefined();
        expect.soft(rows, code).toEqual([]);
      } else {
        expect.soft(reply.status, code).toBe(200);
        expect.soft(rows, code).toHaveLength(1);
        for (const [name, value] of Object.entries(expected)) {
          const echoed = request.row ? body.participants?.row : body;
          if (Array.isArray(value)) {
            expect.soft(echoed?.[name], code).toEqual(value);
            continue;
          }
          const expectedEcho = value && typeof value === "object" ? value.echo : value;
          const expectedStored = value && typeof value === "object" ? value.stored : value;
          expect.soft(echoed?.[name], code).toBe(expectedEcho === null ? null : Number(expectedEcho));
          expect.soft(rows[0]?.[name.toUpperCase()], code).toBe(expectedStored);
        }
      }
    }
  }, false, "limits");
});

// A CHECK constraint refusing a write is no tagged business rejection: 500 INTERNAL_ERROR, as native and Spring.
test("storage constraint failures are internal", async () => {
  const cases: Array<[string, unknown]> = JSON.parse(
    readFileSync(new URL("./constraint-requests.json", import.meta.url), "utf8"),
  );
  await databaseCase(async (t) => {
    const found = await sql<{ table_name: string; column_name: string }>`
      SELECT table_name, column_name FROM information_schema.columns
      WHERE table_schema = current_schema()
        AND (lower(column_name) = 'member_key' OR (lower(table_name) = 'rows' AND lower(column_name) = 'code'))`.execute(t.db);
    expect(found.rows.length, "ROWS.CODE and the two member links").toBeGreaterThanOrEqual(3);
    for (const { table_name, column_name } of found.rows)
      await sql`ALTER TABLE ${sql.id(table_name)} ADD CHECK (${sql.id(column_name)} <> 'bad')`.execute(t.db);
    // A database-side numeric limit (22003) is technical too: ROWS.DIVISOR becomes SMALLINT, so an int the S++ type
    // accepts overflows the column (narrowDivisor on native and Spring).
    const rows = found.rows.find((c) => c.table_name.toLowerCase() === "rows" && c.column_name.toLowerCase() === "code")!.table_name;
    const divisor = await sql<{ column_name: string }>`SELECT column_name FROM information_schema.columns
      WHERE table_schema = current_schema() AND table_name = ${rows} AND lower(column_name) = 'divisor'`.execute(t.db);
    await sql`ALTER TABLE ${sql.id(rows)} ALTER COLUMN ${sql.id(divisor.rows[0].column_name)} SET DATA TYPE smallint`.execute(t.db);
    const mismatches: string[] = [];
    for (const [path, request] of cases) {
      const reply = await post(t.address, path, JSON.stringify(request));
      console.log(`MATRIX|ts|${path}|CHECK|${reply.status}|${reply.text}`);
      if (reply.status !== 500 || reply.text !== '{"error":"INTERNAL_ERROR"}')
        mismatches.push(`${path} -> ${reply.status} ${reply.text}`);
    }
    expect(mismatches).toEqual([]);
  }, false, "limits");
});

test("a timed out pool checkout is unavailable even without a driver code", async () => {
  const pool = new Pool({ connectionString: databaseUrl(), max: 1, connectionTimeoutMillis: 1000 });
  const db = new Kysely({ dialect: confirmingOutcomes(new PostgresDialect({ pool })) });
  const held = await pool.connect();
  try {
    const timeout = await sql`SELECT 1`.execute(db).catch((error: unknown) => error);
    expect(timeout).toBeInstanceOf(Error);
    await probeApp((address) => expectKind(address, "INFRA", () => timeout));
  } finally {
    held.release();
    await db.destroy();
  }
});
