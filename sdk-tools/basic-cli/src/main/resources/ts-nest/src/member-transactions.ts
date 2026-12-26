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

// A member whose key is unique only per array instance of one owner is stored under that instance: its row key is
// (SPP_OWNER, key), SPP_OWNER naming the links table and the owner. The scope it is stored under is technical: it lives
// here, never on the model, the wire or the reply.
const memberOwners = new WeakMap<object, string>();
const memberScopes = new WeakMap<object, Set<string>>();
const touchedMembers = new WeakMap<Transaction<Database>, Set<object>>();

/** The array instance a scoped member row belongs to: the links table and the owner key, encoded as one composite id. */
export function memberScope(links: string, owner: string): string {
  const part = (value: string) => Buffer.from(value, "utf8").toString("base64url");
  const scope = "spp-composite:" + part(links) + "." + part(owner);
  if (scope.length > 512) throw new Rejection("MEMBER_OWNER_TOO_LONG");
  return scope;
}

// The member objects held as stored rows (read, inserted or linked): a system-wide key already stored belongs to
// another member only when the object is none of these.
const storedMembers = new WeakSet<object>();

export function rememberStoredMember(value: object) {
  storedMembers.add(value);
}

export function forgetStoredMember(value: object) {
  storedMembers.delete(value);
}

export function isStoredMember(value: object): boolean {
  return storedMembers.has(value);
}

export function memberOwner(value: object): string | null {
  return memberOwners.get(value) ?? null;
}

export function rememberMemberOwner(value: object, scope: string | null) {
  if (scope === null) memberOwners.delete(value);
  else memberOwners.set(value, scope);
}

/** A scoped member read from, or added to, an array instance. A read (no transaction) starts its membership afresh. */
export function enterMemberScope(trx: Transaction<Database> | null, value: object, scope: string) {
  let scopes = memberScopes.get(value);
  if (scopes === undefined || trx === null) {
    scopes = new Set();
    memberScopes.set(value, scopes);
  }
  scopes.add(scope);
  if (trx !== null) touched(trx).add(value);
}

export function leaveMemberScope(trx: Transaction<Database>, value: object, scope: string) {
  memberScopes.get(value)?.delete(scope);
  touched(trx).add(value);
}

function touched(trx: Transaction<Database>): Set<object> {
  let values = touchedMembers.get(trx);
  if (values === undefined) {
    values = new Set();
    touchedMembers.set(trx, values);
  }
  return values;
}

export async function finishMemberChanges(trx: Transaction<Database>) {
  const values = touchedMembers.get(trx);
  touchedMembers.delete(trx);
  // A scoped member left in two array instances at once has no single row: refuse before anything is cleaned up.
  for (const value of values ?? [])
    if ((memberScopes.get(value)?.size ?? 0) > 1) throw new Rejection("MEMBER_SHARED_WITHOUT_GLOBAL_KEY");
  const actions = cleanups.get(trx);
  if (actions === undefined) return;
  for (const clean of actions) await clean();
  cleanups.delete(trx);
}

// The rows of scoped arrays whose member this transaction removed, by row identity: the key is free again in that
// array instance until the transaction ends. Another object taking it runs replace (the old row goes at once).
const vacatedMembers = new WeakMap<Transaction<Database>, Map<string, { value: object; replace: () => Promise<void> }>>();

export function vacateMember(trx: Transaction<Database>, row: string, value: object, replace: () => Promise<void>) {
  let rows = vacatedMembers.get(trx);
  if (rows === undefined) {
    rows = new Map();
    vacatedMembers.set(trx, rows);
  }
  rows.set(row, { value, replace });
}

/** The member this transaction removed from the row, if any; taken: the array instance holds the key again. */
export function takeVacatedMember(trx: Transaction<Database>, row: string) {
  const rows = vacatedMembers.get(trx);
  const vacated = rows?.get(row);
  rows?.delete(row);
  return vacated;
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
