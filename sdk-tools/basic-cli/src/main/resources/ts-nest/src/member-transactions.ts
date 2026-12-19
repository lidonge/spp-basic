import type { Transaction } from "kysely";
import { decimal, type Decimal } from "./decimal";
import { Rejection } from "./problem";
import type { Database } from "./repository";

const cleanups = new WeakMap<Transaction<Database>, Array<() => Promise<void>>>();

export function deferMemberCleanup(
  trx: Transaction<Database>,
  cleanup: () => Promise<void>,
) {
  let actions = cleanups.get(trx);
  if (actions === undefined) {
    actions = [];
    cleanups.set(trx, actions);
  }
  actions.push(cleanup);
}

export async function finishMemberChanges(trx: Transaction<Database>) {
  const actions = cleanups.get(trx);
  if (actions === undefined) return;
  for (const clean of actions) await clean();
  cleanups.delete(trx);
}

export function memberKey(value: string | Decimal | null): string {
  if (value == null) throw new Rejection("MEMBER_KEY_REQUIRED");
  return String(value);
}

export function orderMembers<T>(
  values: readonly T[] | null,
  value: T,
  order: (item: T) => string | Decimal | null,
  numeric: boolean,
): T[] {
  return [...(values ?? []), value].sort((left, right) => {
    const a = order(left);
    const b = order(right);
    if (a === null) return b === null ? 0 : 1;
    if (b === null) return -1;
    if (numeric) return decimal(a).comparedTo(decimal(b));
    return String(a) < String(b) ? -1 : String(a) > String(b) ? 1 : 0;
  });
}
