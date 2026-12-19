import { createHash } from "node:crypto";
import { sql, type Kysely } from "kysely";
import type { Database } from "./repository";
import { CheckRejection, Rejection } from "./problem";

interface OrderPolicy {
  group: string;
  action: string;
  retentionMs: number;
  duplicate: string;
}

function keyOf(group: string, parts: readonly unknown[]): string {
  let text = group + "|";
  for (const part of parts) {
    if (part == null) throw new Rejection("REQUEST_KEY_REQUIRED");
    const value = String(part);
    if (/^[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]*$/u.test(value))
      throw new Rejection("REQUEST_KEY_REQUIRED");
    text += value.length + ":" + value;
  }
  return createHash("sha256").update(text, "utf8").digest("hex");
}

export async function withOrderKey<T>(
  db: Kysely<Database>,
  policy: OrderPolicy,
  parts: readonly unknown[],
  duplicateReply: () => T,
  dispatch: (previous: string | null) => Promise<T>,
  applied: () => boolean,
): Promise<T> {
  const key = keyOf(policy.group, parts);
  const now = Date.now();
  const until = now + policy.retentionMs;
  if (until <= now || !Number.isSafeInteger(until))
    throw new Rejection("REQUEST_EXPIRED");
  const pending = await sql`INSERT INTO SPP_ORDER_KEYS
    (key_id, op_name, valid_until, ordinal_no) VALUES (${key}, '-', ${until}, 0)
    ON CONFLICT (key_id, op_name) DO NOTHING`.execute(db);
  if (pending.numAffectedRows !== 1n)
    throw new Rejection("REQUEST_RECOVERY_REQUIRED");

  const receipts = await sql<{ op_name: string; valid_until: string; ordinal_no: string }>`
    SELECT op_name, valid_until, ordinal_no FROM SPP_ORDER_KEYS
    WHERE key_id = ${key} AND op_name <> '-' ORDER BY ordinal_no`.execute(db);
  let previous: string | null = null;
  let ordinal = 1n;
  for (const receipt of receipts.rows) {
    const expired = now >= Number(receipt.valid_until);
    if (receipt.op_name === policy.action) {
      await release(db, key);
      if (expired) throw new Rejection("REQUEST_EXPIRED");
      if (policy.duplicate === "success") return duplicateReply();
      throw new CheckRejection(policy.duplicate);
    }
    if (!expired) previous = receipt.op_name;
    ordinal = BigInt(receipt.ordinal_no) + 1n;
  }

  let response: T;
  try {
    response = await dispatch(previous);
  } catch (error) {
    if (error instanceof CheckRejection) await release(db, key);
    throw error;
  }

  if (applied()) {
    const receipt = await sql`UPDATE SPP_ORDER_KEYS
      SET op_name = ${policy.action}, ordinal_no = ${ordinal.toString()}
      WHERE key_id = ${key} AND op_name = '-'`.execute(db);
    if (receipt.numAffectedRows !== 1n) throw new Error("Lost order claim");
  } else await release(db, key);
  return response;
}

async function release(db: Kysely<Database>, key: string) {
  const removed = await sql`DELETE FROM SPP_ORDER_KEYS
    WHERE key_id = ${key} AND op_name = '-'`.execute(db);
  if (removed.numAffectedRows !== 1n) throw new Error("Lost order claim");
}
