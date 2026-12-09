import type { Kysely, Transaction } from "kysely";
import { DecimalValue } from "./decimal";
import type { ResultInfo } from "./model";
import { Rejection } from "./problem";
import {
  confirmIdentity,
  isIdentified,
  rememberStorageIdentity,
  rememberStorageRevision,
  storageIdentity,
  storageRevision,
  type StorageRevision,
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
  const storageRevisions = new Map<object, StorageRevision | null>();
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
    storageRevisions.set(value, storageRevision(value));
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
      rememberStorageRevision(value, storageRevisions.get(value) ?? null);
      rememberStorageIdentity(value, storageIdentities.get(value) ?? null);
    }
  };
}

export async function transactionOutcome<Database>(
  db: Kysely<Database>,
  participants: readonly unknown[],
  result: ResultInfo,
  execute: (trx: Transaction<Database>) => Promise<void>,
  disposition: (rolledBack: boolean) => Promise<void>,
) {
  const restore = checkpoint(participants);
  let boundaryFailure: FailedTransaction | undefined;
  let committed = false;
  try {
    await db.connection().execute(async (connection) => {
      await connection.transaction().execute(async (trx) => {
        try {
          await execute(trx);
        } catch (cause) {
          boundaryFailure = new FailedTransaction(cause);
          throw boundaryFailure;
        }
      });
      committed = true;
    });
  } catch (failed) {
    // The callback failure is returned only after PostgreSQL acknowledges rollback.
    const outcome = committed
      ? "COMMITTED"
      : boundaryFailure && failed === boundaryFailure
        ? "ROLLED_BACK"
        : "UNKNOWN";
    const error =
      boundaryFailure && failed === boundaryFailure
        ? boundaryFailure.cause
        : failed;
    const details = error instanceof Rejection ? error.details : {};
    if (outcome === "ROLLED_BACK") restore();
    result.status = "FAILED";
    result.handled = false;
    result.failure = {
      code: error instanceof Rejection ? error.code : "TRANSACTION_FAILED",
      reason: error instanceof Rejection ? error.code : "TRANSACTION_FAILED",
      serviceName: null,
      resourceName: null,
      phase: details.phase ?? null,
      transactionOutcome: outcome,
      recoveryStatus:
        outcome === "ROLLED_BACK" ? "ROLLED_BACK" : "RECOVERY_REQUIRED",
      attribute: details.attribute ?? null,
      actualValue: details.actualValue ?? null,
      minimum: details.minimum ?? null,
      maximum: details.maximum ?? null,
      causes: [],
      suppressedCodes: [],
    };
    const rolledBack = outcome === "ROLLED_BACK";
    try {
      await disposition(rolledBack);
      result.handled = rolledBack;
    } catch (dispositionError) {
      result.handled = false;
      result.failure.suppressedCodes.push(
        dispositionError instanceof Rejection
          ? dispositionError.code
          : "TRANSACTION_FAILED",
      );
      throw error;
    }
    if (!rolledBack) throw error;
  }
}
