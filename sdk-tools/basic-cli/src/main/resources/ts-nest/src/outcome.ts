import type { Kysely, Transaction } from "kysely";
import type { ResultInfo } from "./model";
import { classifyFailure, OUTCOME_UNKNOWN, outcomeUnknown } from "./infrastructure";
import { Rejection } from "./problem";
import { checkpointParticipants } from "./wire";

export function newResultInfo(): ResultInfo {
  return { status: "PENDING", handled: false, failure: null };
}

class FailedTransaction {
  constructor(readonly cause: unknown) {}
}

export async function transactionOutcome<Database>(
  db: Kysely<Database>,
  participants: readonly unknown[],
  result: ResultInfo,
  execute: (trx: Transaction<Database>) => Promise<void>,
  disposition: (rolledBack: boolean) => Promise<void>,
) {
  const restore = checkpointParticipants(participants);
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
    // A local rollback cannot resolve an uncertain effect reported by the callback.
    const outcome = committed
      ? "COMMITTED"
      : boundaryFailure && failed === boundaryFailure &&
          classifyFailure(failed)?.code !== OUTCOME_UNKNOWN
        ? "ROLLED_BACK"
        : "UNKNOWN";
    const error =
      boundaryFailure && failed === boundaryFailure
        ? boundaryFailure.cause
        : failed;
    // The work may have been applied: whatever the failure, the request answers as an unknown outcome.
    if (outcome !== "ROLLED_BACK") outcomeUnknown(error);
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
      if (rolledBack && classifyFailure(dispositionError)?.code === OUTCOME_UNKNOWN) {
        result.failure.transactionOutcome = "UNKNOWN";
        result.failure.recoveryStatus = "RECOVERY_REQUIRED";
        throw dispositionError;
      }
      throw error;
    }
    if (!rolledBack) throw error;
  }
}
