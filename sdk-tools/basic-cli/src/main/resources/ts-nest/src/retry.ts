import { classifyFailure, OUTCOME_UNKNOWN } from "./infrastructure";
import type { Kysely, Transaction } from "kysely";
import { QuantumBoundRejection, Rejection } from "./problem";

type RunTransaction<Database> = (
  body: (trx: Transaction<Database>) => Promise<void>,
) => Promise<void>;

class RolledBackRejection {
  constructor(readonly cause: Rejection) {}
}

export async function optimisticStep<Database>(
  db: Kysely<Database>,
  retries: number,
  checkpoint: () => () => void,
  execute: (transaction: RunTransaction<Database>) => Promise<void>,
) {
  if (db.isTransaction) {
    await execute((body) => body(db as Transaction<Database>));
    return;
  }
  const restore = checkpoint();
  for (let attempt = 0; ; attempt++) {
    let rollback: RolledBackRejection | undefined;
    try {
      await execute((body) =>
        db.transaction().execute(async (trx) => {
          try {
            await body(trx);
          } catch (error) {
            if (
              !(error instanceof Rejection) ||
              (error.code !== "PERSISTENCE_VERSION_CONFLICT" &&
                error.code !== "PERSISTENCE_ALREADY_EXISTS" &&
                !(error instanceof QuantumBoundRejection))
            )
              throw error;
            rollback = new RolledBackRejection(error);
            throw rollback;
          }
        }),
      );
      return;
    } catch (error) {
      // Kysely returns the callback's error only after rollback and connection cleanup.
      if (rollback === undefined || error !== rollback) throw error;
      // A local rollback does not settle a remote write whose reply was lost.
      const verdict = classifyFailure(rollback);
      if (verdict?.code === OUTCOME_UNKNOWN)
        throw verdict.evidence === rollback ? rollback : rollback.cause;
      restore();
      if (
        rollback.cause.code === "PERSISTENCE_ALREADY_EXISTS" ||
        attempt >= retries
      )
        throw rollback.cause;
    }
  }
}
