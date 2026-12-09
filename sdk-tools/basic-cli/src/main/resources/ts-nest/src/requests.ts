import { createHash, randomUUID } from "node:crypto";
import type { Request, Response } from "express";
import { sql, type Transaction } from "kysely";
import { DecimalValue } from "./decimal";
import { Rejection } from "./problem";
import type { Database } from "./repository";
import { inputAt } from "./wire";

export interface RequestContext {
  readonly caller: string;
  readonly serial: string;
  readonly origin: "USER" | "SERVICE";
  replayed: boolean;
}

interface RequestPolicy {
  service: string;
  retentionMs: number | null;
  windowMs: number | null;
  keys: readonly (readonly string[])[];
  facts: readonly (readonly string[])[];
}

export function webRequestContext(
  request: Request,
  response: Response,
): RequestContext {
  const serial = request.get("X-SPP-Request-Serial")?.trim();
  // Authentication middleware can attach a verified principal. Input headers are not principals.
  const principal: unknown = response.locals.sppPrincipal;
  if (typeof principal === "string" && principal.trim() !== "") {
    if (!serial) throw new Rejection("REQUEST_SERIAL_NUMBER_REQUIRED");
    return { caller: principal, serial, origin: "SERVICE", replayed: false };
  }
  let browser = request.headers.cookie
    ?.split(";")
    .map((entry) => entry.trim())
    .find((entry) => entry.startsWith("spp-client="))
    ?.slice("spp-client=".length);
  if (
    !browser ||
    !/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(browser)
  ) {
    browser = randomUUID();
    response.cookie("spp-client", browser, {
      httpOnly: true,
      sameSite: "lax",
      secure: request.secure,
    });
  }
  return {
    caller: "browser:" + browser,
    serial: serial || randomUUID(),
    origin: "USER",
    replayed: false,
  };
}

function canonical(value: unknown): unknown {
  if (DecimalValue.isDecimal(value)) return value.toString();
  if (Array.isArray(value)) return value.map(canonical);
  if (value !== null && typeof value === "object") {
    const fields = Object.entries(value).sort(([left], [right]) =>
      left < right ? -1 : left > right ? 1 : 0,
    );
    return Object.fromEntries(
      fields.map(([name, fact]) => [name, canonical(fact)]),
    );
  }
  return value ?? null;
}

function digest(value: unknown) {
  return createHash("sha256")
    .update(JSON.stringify(canonical(value)))
    .digest("hex");
}

interface Claim {
  key: string;
  fingerprint: string;
  ttl: number;
}

export async function coordinate<T>(
  trx: Transaction<Database>,
  context: RequestContext | undefined,
  policy: RequestPolicy,
  participants: unknown,
  decode: (value: unknown) => T,
  dispatch: () => Promise<T>,
): Promise<T> {
  if (
    !context ||
    (context.origin === "USER"
      ? policy.windowMs === null
      : policy.retentionMs === null)
  )
    return dispatch();

  const claims: Claim[] = [];
  if (policy.retentionMs !== null) {
    claims.push({
      key: digest([
        "serial",
        context.origin,
        context.caller,
        policy.service,
        context.serial,
      ]),
      fingerprint: digest(participants),
      ttl: policy.retentionMs,
    });
  }
  if (context.origin === "USER" && policy.windowMs !== null) {
    const selected = (paths: RequestPolicy["keys"]) =>
      paths.map((path) => inputAt(participants, path));
    claims.push({
      key: digest([
        "duplicate",
        context.caller,
        policy.service,
        selected(policy.keys),
      ]),
      fingerprint: digest(selected(policy.facts)),
      ttl: policy.windowMs,
    });
  }

  let replay: string | undefined;
  const pending: Claim[] = [];
  for (const claim of claims) {
    const lock = await sql<{ acquired: boolean }>`
      SELECT pg_try_advisory_xact_lock(hashtextextended(${claim.key}, 0)) AS acquired`.execute(
      trx,
    );
    if (!lock.rows[0].acquired) throw new Rejection("REQUEST_IN_PROGRESS");
    const outcome = await sql<{ fingerprint: string; response: string }>`
      SELECT fingerprint, response FROM "SPP_REQUEST_OUTCOMES"
      WHERE request_key = ${claim.key} AND expires_at > statement_timestamp()`.execute(
      trx,
    );
    const stored = outcome.rows[0];
    if (!stored) pending.push(claim);
    else {
      if (stored.fingerprint !== claim.fingerprint)
        throw new Rejection("REQUEST_ID_REUSED");
      replay = stored.response;
      break;
    }
  }

  const result =
    replay === undefined ? await dispatch() : decode(JSON.parse(replay));
  for (const claim of pending) {
    const response = replay ?? JSON.stringify(result);
    await sql`
      INSERT INTO "SPP_REQUEST_OUTCOMES" (request_key, fingerprint, response, expires_at)
      VALUES (${claim.key}, ${claim.fingerprint}, ${response},
              statement_timestamp() + ${claim.ttl} * INTERVAL '1 millisecond')
      ON CONFLICT (request_key) DO UPDATE SET fingerprint = EXCLUDED.fingerprint,
        response = EXCLUDED.response, expires_at = EXCLUDED.expires_at`.execute(
      trx,
    );
  }
  context.replayed = replay !== undefined;
  return result;
}
