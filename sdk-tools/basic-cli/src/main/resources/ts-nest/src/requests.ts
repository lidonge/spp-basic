import { createHash, randomUUID } from "node:crypto";
import type { Request, Response } from "express";
import { sql, type Kysely, type Transaction } from "kysely";
import { DecimalValue } from "./decimal";
import { Rejection } from "./problem";
import { observeCommits } from "./infrastructure";
import type { Database } from "./repository";
import { inputAt } from "./wire";

// @coordinated
import { InternalServerErrorException } from "@nestjs/common";
import { outcomeUnknown } from "./infrastructure";

const PENDING = '{"error":"REQUEST_IN_PROGRESS"}';
const UNWRITABLE = '{"error":"REQUEST_REPLY_UNWRITABLE"}';

function unwritable(cause?: unknown) {
  return outcomeUnknown(new InternalServerErrorException({ error: "REQUEST_REPLY_UNWRITABLE" }, { cause }));
}

// Keep the failure as the outcome of the work. Report it only once the transaction commits.
type Outcome = { response: string; failure?: InternalServerErrorException };

function encodeReply(value: unknown): Outcome {
  try {
    const response = replyJson(value);
    if (response !== undefined) return { response };
  } catch (cause) {
    return { response: UNWRITABLE, failure: unwritable(cause) };
  }
  return { response: UNWRITABLE, failure: unwritable() };
}

// @cycles
// Model readers default absent references to null. A cut field must stay absent
// on replay, while a null in the stored reply must remain an explicit null.
function decodeReply<T>(text: string, decode: (value: unknown) => T): T {
  const stored = JSON.parse(text);
  const reply = decode(stored);
  function restore(value: unknown, input: unknown) {
    if (!value || typeof value !== "object" || !input || typeof input !== "object") return;
    for (const [key, fact] of Object.entries(value)) {
      if (fact === null && !Object.hasOwn(input, key)) Reflect.deleteProperty(value, key);
      else restore(fact, Reflect.get(input, key));
    }
  }
  restore(reply, stored);
  return reply;
}

// @endcycles
export function unwrapReply<T>(result: T | InternalServerErrorException): T {
  if (result instanceof InternalServerErrorException) throw result;
  return result;
}

// @context
// @end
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

function configured(
  context: RequestContext | undefined,
  policy: RequestPolicy,
): context is RequestContext {
  return (
    context !== undefined &&
    (context.origin === "USER"
      ? policy.windowMs !== null
      : policy.retentionMs !== null)
  );
}

function requestClaims(
  context: RequestContext,
  policy: RequestPolicy,
  participants: unknown,
): Claim[] {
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

  return claims;
}

async function findOutcome(db: Kysely<Database>, claim: Claim) {
  const outcome = await sql<{ fingerprint: string; response: string }>`
    SELECT fingerprint, response FROM "SPP_REQUEST_OUTCOMES"
    WHERE request_key = ${claim.key} AND expires_at > statement_timestamp()`.execute(
    db,
  );
  const stored = outcome.rows[0];
  if (stored && stored.fingerprint !== claim.fingerprint)
    throw new Rejection("REQUEST_ID_REUSED");
// @coordinated
  // Older deployments used an empty string for an interrupted request.
  if (stored?.response === "" || stored?.response === PENDING)
    throw new Rejection("REQUEST_IN_PROGRESS");
  if (stored?.response === UNWRITABLE) throw unwritable();
// @context
  if (stored?.response === "") throw new Rejection("REQUEST_IN_PROGRESS");
// @end
  return stored?.response;
}

async function saveOutcome(
  db: Kysely<Database>,
  claim: Claim,
  response: string,
) {
  await sql`
    INSERT INTO "SPP_REQUEST_OUTCOMES" (request_key, fingerprint, response, expires_at)
    VALUES (${claim.key}, ${claim.fingerprint}, ${response},
// @coordinated
            CASE WHEN ${response === PENDING} THEN 'infinity'::timestamptz
// @context
            CASE WHEN ${response} = '' THEN 'infinity'::timestamptz
// @end
              ELSE statement_timestamp() + ${claim.ttl} * INTERVAL '1 millisecond' END)
    ON CONFLICT (request_key) DO UPDATE SET fingerprint = EXCLUDED.fingerprint,
      response = EXCLUDED.response, expires_at = EXCLUDED.expires_at`.execute(
    db,
  );
}

export async function coordinate<T>(
  trx: Transaction<Database>,
  context: RequestContext | undefined,
  policy: RequestPolicy,
  participants: unknown,
  decode: (value: unknown) => T,
  dispatch: () => Promise<T>,
// @coordinated
): Promise<T | InternalServerErrorException> {
// @context
): Promise<T> {
// @end
  if (!configured(context, policy)) return dispatch();

  let replay: string | undefined;
  const pending: Claim[] = [];
  for (const claim of requestClaims(context, policy, participants)) {
    const lock = await sql<{ acquired: boolean }>`
      SELECT pg_try_advisory_xact_lock(hashtextextended(${claim.key}, 0)) AS acquired`.execute(
      trx,
    );
    if (!lock.rows[0].acquired) throw new Rejection("REQUEST_IN_PROGRESS");
    const response = await findOutcome(trx, claim);
    if (response !== undefined) {
      replay = response;
      break;
    }
    pending.push(claim);
  }

  const result =
    replay === undefined ? await dispatch() : decode(JSON.parse(replay));
// @coordinated
  const outcome: Outcome = replay === undefined ? encodeReply(result) : { response: replay };
  for (const claim of pending) await saveOutcome(trx, claim, outcome.response);
  context.replayed = replay !== undefined;
  return outcome.failure ?? result;
// @context
  for (const claim of pending)
    await saveOutcome(trx, claim, replay ?? JSON.stringify(result));
  context.replayed = replay !== undefined;
  return result;
// @end
}

type Confirm<T> = (
  trx: Transaction<Database>,
  result: T | null,
) => Promise<void>;

export async function coordinateLocal<T>(
  db: Kysely<Database>,
  context: RequestContext | undefined,
  policy: RequestPolicy,
  participants: unknown,
  decode: (value: unknown) => T,
  dispatch: (connection: Kysely<Database>, confirm: Confirm<T>) => Promise<T>,
): Promise<T> {
  if (!configured(context, policy)) return dispatch(db, async () => {});

  return observeCommits(() => db.connection().execute(async (connection) => {
    // Session locks keep claims exclusive across distinct source transactions.
    const locked: Claim[] = [];
    const claims = requestClaims(context, policy, participants);
    let requestFailure: unknown;
    try {
      for (const claim of claims) {
        const lock = await sql<{ acquired: boolean }>`
          SELECT pg_try_advisory_lock(hashtextextended(${claim.key}, 0)) AS acquired`.execute(
          connection,
        );
        if (!lock.rows[0].acquired) throw new Rejection("REQUEST_IN_PROGRESS");
        locked.push(claim);
      }

      const pending: Claim[] = [];
      for (const claim of claims) {
        const replay = await findOutcome(connection, claim);
        if (replay !== undefined) {
          const result = decode(JSON.parse(replay));
          // A business-key hit also completes the new serial for its own retention period.
          for (const missed of pending) await saveOutcome(connection, missed, replay);
          context.replayed = true;
          return result;
        }
        pending.push(claim);
      }

// @coordinated
      let failure: InternalServerErrorException | undefined;
      let pendingReceipt = false;
      const confirm: Confirm<T> = async (trx, receipt) => {
        // Keep earlier commits from being repeated after an interruption.
        const outcome: Outcome = receipt === null ? { response: PENDING } : encodeReply(receipt);
        for (const claim of claims) await saveOutcome(trx, claim, outcome.response);
        failure = outcome.failure;
        pendingReceipt = receipt === null;
      };
      const result = await dispatch(connection, confirm);
      if (pendingReceipt) {
        const save = () => connection.transaction().execute((trx) => confirm(trx, result));
        try {
          await save();
        } catch (failure) {
          // The session still owns all locks. Only retry the receipt, never the dispatch.
          await save();
          throw failure;
        }
      }
      if (failure) throw failure;
// @context
      let pendingReceipt = false;
      const result = await dispatch(connection, async (trx, receipt) => {
        // Keep earlier commits from being repeated after an interruption.
        const response = receipt === null ? "" : JSON.stringify(receipt);
        for (const claim of claims) await saveOutcome(trx, claim, response);
        pendingReceipt = receipt === null;
      });
      if (pendingReceipt) {
        const save = () => connection.transaction().execute(async (trx) => {
          for (const claim of claims)
            await saveOutcome(trx, claim, JSON.stringify(result));
        });
        try {
          await save();
        } catch (failure) {
          // The session still owns all locks. Only retry the receipt, never the dispatch.
          await save();
          throw failure;
        }
      }
// @end
      context.replayed = false;
      return result;
    } catch (failure) {
      requestFailure = failure;
      throw failure;
    } finally {
      const failures: unknown[] = [];
      for (const claim of locked.reverse()) {
        try {
          await sql`SELECT pg_advisory_unlock(hashtextextended(${claim.key}, 0))`.execute(connection);
        } catch (failure) {
          failures.push(failure);
        }
      }
      // Preserve the original commit or rollback evidence when cleanup also fails.
      if (failures.length && requestFailure !== undefined) failures.unshift(requestFailure);
      if (failures.length === 1) throw failures[0];
      if (failures.length > 1) throw new AggregateError(failures);
    }
  }));
}
