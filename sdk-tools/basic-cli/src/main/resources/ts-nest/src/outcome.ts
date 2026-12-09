import type { Kysely, Transaction } from "kysely";
import { DecimalValue } from "./decimal";
import type { ResultInfo } from "./model";
import { Rejection } from "./problem";
import {
  confirmIdentity,
  isIdentified,
  rememberStorageIdentity,
  storageIdentity,
} from "./wire";

export function newResultInfo(): ResultInfo {
  return { status: "PENDING", handled: false, failure: null };
}

class FailedTransaction {
  constructor(readonly cause: unknown) {}
}

function checkpoint(participants: readonly unknown[]) {
  const snapshots = new Map<object, Record<string, unknown>>();
  const identified = new Set<object>();
  const storageIdentities = new Map<object, string | null>();
  function capture(value: unknown) {
    if (
      typeof value !== "object" ||
      value === null ||
      DecimalValue.isDecimal(value) ||
      snapshots.has(value)
    )
      return;
    const snapshot = { ...value };
    snapshots.set(value, snapshot);
    if (isIdentified(value)) identified.add(value);
    storageIdentities.set(value, storageIdentity(value));
    for (const fact of Object.values(snapshot)) capture(fact);
  }
  participants.forEach(capture);
  return () => {
    for (const [value, snapshot] of snapshots) {
      for (const key of Object.keys(value)) Reflect.deleteProperty(value, key);
      if (Array.isArray(value)) value.length = 0;
      Object.assign(value, snapshot);
      confirmIdentity(value, identified.has(value));
      rememberStorageIdentity(value, storageIdentities.get(value) ?? null);
    }
  };
}

export async function transactionOutcome<Database>(
  db: Kysely<Database>,
  participants: readonly unknown[],
  result: ResultInfo,
  execute: (trx: Transaction<Database>) => Promise<void>,
  disposition: () => Promise<void>,
) {
  const restore = checkpoint(participants);
  let boundaryFailure: FailedTransaction | undefined;
  try {
    await db.transaction().execute(async (trx) => {
      try {
        await execute(trx);
      } catch (cause) {
        boundaryFailure = new FailedTransaction(cause);
        throw boundaryFailure;
      }
    });
  } catch (failed) {
    // Kysely rethrows the callback's error only after PostgreSQL acknowledges rollback.
    if (!boundaryFailure || failed !== boundaryFailure) throw failed;
    const error = boundaryFailure.cause;
    const details = error instanceof Rejection ? error.details : {};
    restore();
    result.status = "FAILED";
    result.handled = false;
    result.failure = {
      code: error instanceof Rejection ? error.code : "TRANSACTION_FAILED",
      reason: error instanceof Rejection ? error.code : "TRANSACTION_FAILED",
      serviceName: null,
      resourceName: null,
      phase: details.phase ?? null,
      transactionOutcome: "ROLLED_BACK",
      recoveryStatus: "ROLLED_BACK",
      attribute: details.attribute ?? null,
      actualValue: details.actualValue ?? null,
      minimum: details.minimum ?? null,
      maximum: details.maximum ?? null,
      causes: [],
      suppressedCodes: [],
    };
    try {
      await disposition();
      result.handled = true;
    } catch (dispositionError) {
      if (dispositionError instanceof Rejection)
        result.failure.suppressedCodes.push(dispositionError.code);
      throw error;
    }
  }
}
