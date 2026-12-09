import { Logger } from "@nestjs/common";
import { Rejection } from "./problem";

type Phase = "before" | "after" | "failure";

export async function traceInvocation<T>(
  service: string,
  bindings: ReadonlyArray<readonly [Phase, string]>,
  call: () => Promise<T>,
) {
  function record(phase: Phase, error?: unknown) {
    for (const [event, logger] of bindings) {
      if (event !== phase) continue;
      try {
        Logger.debug(
          { service, phase, code: error instanceof Rejection ? error.code : undefined },
          logger,
        );
      } catch {
        // Observers cannot interrupt an application transaction.
      }
    }
  }
  record("before");
  try {
    const result = await call();
    record("after");
    return result;
  } catch (error) {
    record("failure", error);
    throw error;
  }
}
