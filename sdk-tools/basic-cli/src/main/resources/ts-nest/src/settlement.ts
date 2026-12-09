import { sql, type Transaction } from "kysely";
import { add, decimal, DecimalValue, type Decimal } from "./decimal";
import { Rejection } from "./problem";
import type { Database } from "./repository";
import { storageError } from "./storage/errors";

export interface Leg {
  table: string;
  keyColumn: string;
  balanceColumn: string;
  attribute: string;
  key: Decimal | string | null;
  minimum: Decimal | null;
  maximum: Decimal | null;
  hydrate: (balance: Decimal) => void;
}

type LockedLeg = Leg & { key: Decimal | string };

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
      if (leg.key === null) throw new Rejection("PERSISTENCE_NOT_FOUND");
      const locked = { ...leg, key: leg.key };
      const key = JSON.stringify([
        leg.table,
        leg.keyColumn,
        leg.balanceColumn,
        leg.key.toString(),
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
    if (!debit || !credit) throw new Error("Missing locked transfer position");
    if (!debit.active.includes(source)) debit.active.push(source);
    if (!credit.active.includes(destination)) credit.active.push(destination);
    if (debit === credit || amount.isZero()) return;

    debit.movement = add(debit.movement, amount.negated());
    credit.movement = add(credit.movement, amount);
    this.transfers.push({ debit: debit.leg, credit: credit.leg, amount });
  }

  async apply() {
    const used = this.ordered().filter(
      (position) => position.active.length !== 0,
    );
    const final = new Map<Position, Decimal>();
    for (const position of used) {
      const proposed = add(position.balance, position.movement);
      for (const leg of position.active) {
        const { minimum, maximum } = leg;
        if (minimum !== null && maximum !== null && minimum.gt(maximum))
          throw new Rejection("QUANTUM_INTERVAL_INVALID");
        if (
          (minimum !== null && proposed.lt(minimum)) ||
          (maximum !== null && proposed.gt(maximum))
        )
          throw new Rejection("QUANTUM_BOUND_REJECTED", {
            phase: "QUANTUM_SETTLEMENT",
            attribute: leg.attribute,
            actualValue: proposed.toFixed(),
            minimum: minimum?.toFixed(),
            maximum: maximum?.toFixed(),
          });
      }
      final.set(position, proposed);
    }

    try {
      for (const position of used) {
        if (!position.movement.isZero())
          await writeBalance(this.trx, position.leg, final.get(position)!);
      }
      for (const { debit, credit, amount } of this.transfers) {
        await sql`INSERT INTO "SPP_TRANSFER_JOURNAL"
          ("SOURCE_ATTRIBUTE", "SOURCE_KEY", "DESTINATION_ATTRIBUTE", "DESTINATION_KEY", "AMOUNT")
          VALUES (${debit.attribute}, ${debit.key.toString()}, ${credit.attribute},
                  ${credit.key.toString()}, ${amount.toString()})`.execute(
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
    (DecimalValue.isDecimal(first.key) && DecimalValue.isDecimal(second.key)
      ? first.key.cmp(second.key)
      : compare(first.key.toString(), second.key.toString())) ||
    compare(first.balanceColumn, second.balanceColumn)
  );
}

async function readBalance(trx: Transaction<Database>, leg: LockedLeg) {
  const { rows } = await sql<{ balance: string }>`
    SELECT ${sql.ref(leg.balanceColumn)} AS balance
    FROM ${sql.table(leg.table)}
    WHERE ${sql.ref(leg.keyColumn)} = ${leg.key.toString()}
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
    WHERE ${sql.ref(leg.keyColumn)} = ${leg.key.toString()}`.execute(trx);
  if (result.numAffectedRows !== 1n)
    throw new Rejection("QUANTUM_GUARD_MISMATCH");
}
