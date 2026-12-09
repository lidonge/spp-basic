import { sql, type Transaction } from "kysely";
import { decimal, DecimalValue, type Decimal } from "./decimal";
import { Rejection } from "./problem";
import type { Database } from "./repository";
import { storageError } from "./storage/errors";

interface Leg {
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

export async function settle(
  trx: Transaction<Database>,
  source: Leg,
  destination: Leg,
  scale: number,
  evaluateAmount: () => Decimal | null,
) {
  if (source.key === null || destination.key === null)
    throw new Rejection("PERSISTENCE_NOT_FOUND");
  const debit = { ...source, key: source.key };
  const credit = { ...destination, key: destination.key };

  if (ascending(debit, credit)) {
    await hydrate(trx, debit);
    await hydrate(trx, credit);
  } else {
    await hydrate(trx, credit);
    await hydrate(trx, debit);
  }

  const amount = evaluateAmount();
  if (amount === null || amount.lt(0))
    throw new Rejection("QUANTUM_TRANSFER_INVALID_AMOUNT");
  if (amount.decimalPlaces() > scale)
    throw new Rejection("QUANTUM_AMOUNT_ARITHMETIC");

  const samePosition =
    debit.table === credit.table &&
    debit.balanceColumn === credit.balanceColumn &&
    debit.key.toString() === credit.key.toString();
  try {
    await writeBalance(
      trx,
      debit,
      samePosition ? decimal(0) : amount.negated(),
    );
    await writeBalance(trx, credit, samePosition ? decimal(0) : amount);
    if (!samePosition && !amount.isZero()) {
      await sql`INSERT INTO "SPP_TRANSFER_JOURNAL"
        ("SOURCE_ATTRIBUTE", "SOURCE_KEY", "DESTINATION_ATTRIBUTE", "DESTINATION_KEY", "AMOUNT")
        VALUES (${debit.attribute}, ${debit.key.toString()}, ${credit.attribute},
                ${credit.key.toString()}, ${amount.toString()})`.execute(trx);
    }
  } catch (error) {
    storageError(error);
  }
}

function ascending(first: LockedLeg, second: LockedLeg): boolean {
  if (first.table !== second.table) return first.table < second.table;
  if (DecimalValue.isDecimal(first.key) && DecimalValue.isDecimal(second.key))
    return first.key.lte(second.key);
  return first.key.toString() <= second.key.toString();
}

async function hydrate(trx: Transaction<Database>, leg: LockedLeg) {
  const { rows } = await sql<{ balance: string }>`
    SELECT ${sql.ref(leg.balanceColumn)} AS balance
    FROM ${sql.table(leg.table)}
    WHERE ${sql.ref(leg.keyColumn)} = ${leg.key.toString()}
    FOR UPDATE`.execute(trx);
  if (rows.length !== 1) throw new Rejection("PERSISTENCE_NOT_FOUND");
  leg.hydrate(decimal(rows[0].balance));
}

async function writeBalance(
  trx: Transaction<Database>,
  leg: LockedLeg,
  change: Decimal,
) {
  const column = sql.ref(leg.balanceColumn);
  const proposed = sql`${column} + ${change.toString()}::numeric`;
  const minimum =
    leg.minimum === null
      ? sql`TRUE`
      : sql`${proposed} >= ${leg.minimum.toString()}::numeric`;
  const maximum =
    leg.maximum === null
      ? sql`TRUE`
      : sql`${proposed} <= ${leg.maximum.toString()}::numeric`;
  const result = await sql<{ balance: string }>`
    UPDATE ${sql.table(leg.table)}
    SET ${column} = ${proposed}
    WHERE ${sql.ref(leg.keyColumn)} = ${leg.key.toString()} AND ${minimum} AND ${maximum}
    RETURNING ${column} AS balance`.execute(trx);
  if (result.numAffectedRows !== 1n)
    throw new Rejection("QUANTUM_BOUND_REJECTED");
  leg.hydrate(decimal(result.rows[0].balance));
}
