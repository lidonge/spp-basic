import { sql, type Transaction } from "kysely";
import { add, assignDecimal, decimal, DecimalValue, integer, type Decimal } from "./decimal";
import { QuantumBoundRejection, Rejection } from "./problem";
import type { Database } from "./repository";
import { storageError } from "./storage/errors";

/** One part of a row key. */
export type KeyPart = Decimal | string | boolean;

export interface Leg {
  table: string;
  /** The key columns, in key order. */
  keyColumns: string[];
  balanceColumn: string;
  /** The declared capacity of the balance. */
  capacity: { bits: 32 | 64 } | { precision: number; scale: number };
  attribute: string;
  /** The key value, or for a composite key the list of its parts in key order. */
  key: KeyPart | Array<KeyPart | null> | null;
  minimum: Decimal | null;
  maximum: Decimal | null;
  hydrate: (balance: Decimal) => void;
}

type LockedLeg = Leg & {
  /** The key parts, one per key column. */
  parts: KeyPart[];
  /** The key as the transfer journal names it. */
  identity: string;
};

/** The journal name of a composite key: the same encoding as the native transfer journal. */
export function compositeKey(parts: KeyPart[]): string {
  return (
    "spp-composite:" +
    parts
      .map((part) => Buffer.from(part.toString(), "utf8").toString("base64url"))
      .join(".")
  );
}

function keyParts(leg: Leg): KeyPart[] | null {
  const key = leg.key;
  if (key === null) return null;
  const parts = Array.isArray(key) ? key : [key];
  if (parts.length !== leg.keyColumns.length || parts.some((part) => part === null))
    return null;
  return parts as KeyPart[];
}

/** True when the leg names a row: a transfer that executes needs it, one that is skipped does not. */
export function identified(leg: Leg): boolean {
  return keyParts(leg) !== null;
}

type Position = {
  leg: LockedLeg;
  balance: Decimal;
  movement: Decimal;
  active: Leg[];
};

export class Settlement {
  private readonly positions = new Map<string, Position>();
  private readonly included = new Map<Leg, Position>();
  private readonly transfers: Array<{
    debit: LockedLeg;
    credit: LockedLeg;
    amount: Decimal;
  }> = [];

  constructor(private readonly trx: Transaction<Database>) {}

  async lock(legs: Leg[]) {
    for (const leg of legs) {
      const parts = keyParts(leg);
      if (parts === null) throw new Rejection("PERSISTENCE_NOT_FOUND");
      const identity =
        parts.length === 1 ? parts[0].toString() : compositeKey(parts);
      const locked = { ...leg, parts, identity };
      const key = JSON.stringify([
        leg.table,
        leg.keyColumns,
        leg.balanceColumn,
        identity,
      ]);
      let position = this.positions.get(key);
      if (!position) {
        position = {
          leg: locked,
          balance: decimal(0),
          movement: decimal(0),
          active: [],
        };
        this.positions.set(key, position);
      }
      this.included.set(leg, position);
    }
    for (const position of this.ordered())
      position.balance = await readBalance(this.trx, position.leg);
    for (const [leg, position] of this.included) leg.hydrate(position.balance);
  }

  stage(source: Leg, destination: Leg, scale: number, amount: Decimal | null) {
    if (amount === null || amount.lt(0))
      throw new Rejection("QUANTUM_TRANSFER_INVALID_AMOUNT");
    if (amount.decimalPlaces() > scale)
      throw new Rejection("QUANTUM_AMOUNT_ARITHMETIC");

    const debit = this.included.get(source);
    const credit = this.included.get(destination);
    if (!debit || !credit) throw new Rejection("PERSISTENCE_NOT_FOUND");
    if (!debit.active.includes(source)) debit.active.push(source);
    if (!credit.active.includes(destination)) credit.active.push(destination);
    if (debit === credit || amount.isZero()) return;

    debit.movement = add(debit.movement, amount.negated());
    credit.movement = add(credit.movement, amount);
    this.transfers.push({ debit: debit.leg, credit: credit.leg, amount });
  }

  /**
   * Applies the net movement of the update. `constraints` is the update's check(...) list: it runs once, after the
   * transfers and before the bounds of the net result, on facts that hold the balances after the update.
   */
  async apply(constraints?: () => void) {
    const used = this.ordered().filter(
      (position) => position.active.length !== 0,
    );
    const final = new Map<Position, Decimal>();
    for (const position of used)
      final.set(position, add(position.balance, position.movement));
    if (constraints) {
      for (const [leg, position] of this.included) {
        const balance = final.get(position);
        if (balance !== undefined) leg.hydrate(balance);
      }
      constraints();
    }
    // A balance beyond its declared precision or integer range is the caller's amount rejection, reported before
    // any bound (as native); the database limit (22003) below it is technical.
    for (const position of used) {
      if (position.movement.isZero()) continue;
      const { capacity } = position.leg;
      const balance = final.get(position)!;
      if ("bits" in capacity) integer(balance, capacity.bits);
      else assignDecimal(balance, capacity.precision, capacity.scale, 7);
    }

    for (const position of used) {
      const proposed = final.get(position)!;
      for (const leg of position.active) {
        const { minimum, maximum } = leg;
        if (minimum !== null && maximum !== null && minimum.gt(maximum))
          throw new Rejection("QUANTUM_INTERVAL_INVALID");
        if (
          (minimum !== null && proposed.lt(minimum)) ||
          (maximum !== null && proposed.gt(maximum))
        )
          throw new QuantumBoundRejection({
            phase: "QUANTUM_SETTLEMENT",
            attribute: leg.attribute,
            actualValue: proposed.toFixed(),
            minimum: minimum?.toFixed(),
            maximum: maximum?.toFixed(),
          });
      }
    }

    try {
      for (const position of used) {
        if (!position.movement.isZero())
          await writeBalance(this.trx, position.leg, final.get(position)!);
      }
      for (const { debit, credit, amount } of this.transfers) {
        await sql`INSERT INTO "SPP_TRANSFER_JOURNAL"
          ("SOURCE_ATTRIBUTE", "SOURCE_KEY", "DESTINATION_ATTRIBUTE", "DESTINATION_KEY", "AMOUNT")
          VALUES (${debit.attribute}, ${debit.identity}, ${credit.attribute},
                  ${credit.identity}, ${amount.toString()})`.execute(
          this.trx,
        );
      }
    } catch (error) {
      storageError(error);
    }
    for (const [leg, position] of this.included) {
      const balance = final.get(position);
      if (balance !== undefined) leg.hydrate(balance);
    }
  }

  private ordered() {
    return Array.from(this.positions.values()).sort((first, second) =>
      compareKeys(first.leg, second.leg),
    );
  }
}

function compareKeys(first: LockedLeg, second: LockedLeg): number {
  const compare = (left: string, right: string) =>
    left === right ? 0 : left < right ? -1 : 1;
  return (
    compare(first.table, second.table) ||
    compareParts(first.parts, second.parts) ||
    compare(first.balanceColumn, second.balanceColumn)
  );
}

function compareParts(first: KeyPart[], second: KeyPart[]): number {
  for (let index = 0; index < Math.min(first.length, second.length); index++) {
    const left = first[index];
    const right = second[index];
    const order =
      DecimalValue.isDecimal(left) && DecimalValue.isDecimal(right)
        ? left.cmp(right)
        : left.toString() === right.toString()
          ? 0
          : left.toString() < right.toString()
            ? -1
            : 1;
    if (order !== 0) return order;
  }
  return first.length - second.length;
}

function keyPredicate(leg: LockedLeg) {
  return sql.join(
    leg.keyColumns.map(
      (column, index) =>
        sql`${sql.ref(column)} = ${leg.parts[index].toString()}`,
    ),
    sql` AND `,
  );
}

async function readBalance(trx: Transaction<Database>, leg: LockedLeg) {
  const { rows } = await sql<{ balance: string }>`
    SELECT ${sql.ref(leg.balanceColumn)} AS balance
    FROM ${sql.table(leg.table)}
    WHERE ${keyPredicate(leg)}
    FOR UPDATE`.execute(trx);
  if (rows.length !== 1) throw new Rejection("PERSISTENCE_NOT_FOUND");
  return decimal(rows[0].balance);
}

async function writeBalance(
  trx: Transaction<Database>,
  leg: LockedLeg,
  balance: Decimal,
) {
  const result = await sql`
    UPDATE ${sql.table(leg.table)}
    SET ${sql.ref(leg.balanceColumn)} = ${balance.toString()}
    WHERE ${keyPredicate(leg)}`.execute(trx);
  if (result.numAffectedRows !== 1n)
    throw new Rejection("QUANTUM_GUARD_MISMATCH");
}
