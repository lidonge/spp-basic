import { AsyncLocalStorage } from "node:async_hooks";
import { ArgumentsHost, Catch, HttpException } from "@nestjs/common";
import { BaseExceptionFilter } from "@nestjs/core";
import type { Request, Response } from "express";
import type { Dialect, Driver } from "kysely";
import { Rejection } from "./problem";

// A request that failed because the database or the network failed answers 503 with Retry-After: 1, in the shape of
// the native target: SPP_OUTCOME_UNKNOWN when the work may have been applied (the database did not confirm a commit
// or a rollback, or a remote write is in doubt), SPP_INFRA_UNAVAILABLE when the failure carries a network error code
// or a PostgreSQL SQLSTATE of class 08, 53, 57 or 40. The unknown outcome wins when both are in the chain.
//
// retry: "same-request-key" only says that a resend must carry the same X-SPP-Request-Serial; it does not make the
// resend safe: only a scenario that claims its request key meets the earlier attempt, any other resend may run
// again. The detail is a code or a class name, never a message (a driver message names hosts and SQL text).

export const OUTCOME_UNKNOWN = "SPP_OUTCOME_UNKNOWN";
export const INFRA_UNAVAILABLE = "SPP_INFRA_UNAVAILABLE";

export interface FailureVerdict {
  code: typeof OUTCOME_UNKNOWN | typeof INFRA_UNAVAILABLE;
  /** The failure in the chain that showed it. */
  evidence: object;
  detail: string;
}

const unknownOutcomes = new WeakMap<object, string | undefined>();

/**
 * Records that the work of the failed request may have been applied (a commit or a rollback that was not confirmed,
 * a remote write in doubt, a transaction whose outcome is unknown). Returns the failure, so a throw site can write
 * `throw outcomeUnknown(error)`. A failure recorded already keeps its first detail.
 */
export function outcomeUnknown<T>(failure: T, detail?: string): T {
  if (typeof failure === "object" && failure !== null && !unknownOutcomes.has(failure))
    unknownOutcomes.set(failure, detail);
  return failure;
}

const poolTimeouts = new WeakSet<object>();
const NETWORK = new Set([
  "ECONNREFUSED",
  "ECONNRESET",
  "ETIMEDOUT",
  "EPIPE",
  "EHOSTUNREACH",
  "ENETUNREACH",
  "ENOTFOUND",
  "EAI_AGAIN",
]);
// SQLSTATE classes: 08 connection, 53 insufficient resources, 57 operator intervention, 40 transaction rollback
const SQLSTATE = /^(08|53|57|40)[0-9A-Z]{3}$/;

/**
 * The meaning of a failure, or undefined when it is neither an unknown outcome nor unavailable. A business rejection
 * or an HttpException is never unavailable; it is an unknown outcome only when it was recorded as one (a rejection
 * after a remote write, in a transaction whose outcome is therefore unknown).
 */
export function classifyFailure(failure: unknown): FailureVerdict | undefined {
  const answered = failure instanceof Rejection || failure instanceof HttpException;
  const seen = new Set<object>();
  const pending: unknown[] = [failure];
  let infrastructure: object | undefined;
  while (pending.length > 0) {
    const at = pending.shift();
    if (typeof at !== "object" || at === null || seen.has(at)) continue;
    seen.add(at);
    if (unknownOutcomes.has(at))
      return { code: OUTCOME_UNKNOWN, evidence: at, detail: unknownOutcomes.get(at) ?? nameOf(at) };
    if (!answered && !infrastructure && !(at instanceof Rejection)) {
      const code = (at as { code?: unknown }).code;
      if (poolTimeouts.has(at) || (typeof code === "string" && (NETWORK.has(code) || SQLSTATE.test(code))))
        infrastructure = at;
    }
    const cause = (at as { cause?: unknown }).cause;
    if (cause !== undefined) pending.push(cause);
    // A host name with several addresses fails with one error per address.
    if (at instanceof AggregateError) pending.push(...at.errors);
  }
  return infrastructure
    ? { code: INFRA_UNAVAILABLE, evidence: infrastructure, detail: nameOf(infrastructure) }
    : undefined;
}

function nameOf(failure: object): string {
  const code = (failure as { code?: unknown }).code;
  return typeof code === "string" ? code : failure.constructor?.name ?? "Error";
}

// Session locks, follow-up receipts and release outlive individual driver transactions.
const requestOutcome = new AsyncLocalStorage<{ committed: boolean }>();

export function observeCommits<T>(action: () => Promise<T>): Promise<T> {
  const request = { committed: false };
  return requestOutcome.run(request, async () => {
    try {
      return await action();
    } catch (failure) {
      throw request.committed ? outcomeUnknown(failure) : failure;
    }
  });
}

/** The dialect with a driver that records a failed commit or rollback as an unknown outcome. */
export function confirmingOutcomes(dialect: Dialect): Dialect {
  return new Proxy(dialect, {
    get(target, property, receiver) {
      if (property !== "createDriver") return Reflect.get(target, property, receiver);
      return () => {
        const driver = target.createDriver();
        // A release failure can replace the result of a committed transaction. Forget the
        // evidence before returning the connection to the pool, even if release fails.
        const mayHaveCommitted = new WeakSet<object>();
        return new Proxy(driver, {
          get(inner, name, innerReceiver) {
            const value = Reflect.get(inner, name, innerReceiver);
            if (typeof value !== "function") return value;
            if (name === "acquireConnection") return async () => {
              try {
                return await inner.acquireConnection();
              } catch (failure) {
                // pg-pool gives these two timeouts no code. Only trust them at checkout.
                if (failure instanceof Error && (
                  failure.message === "timeout exceeded when trying to connect" ||
                  failure.message === "Connection terminated due to connection timeout"
                )) poolTimeouts.add(failure);
                throw failure;
              }
            };
            if (name !== "commitTransaction" && name !== "rollbackTransaction" && name !== "releaseConnection")
              return value.bind(inner);
            return async (connection: object) => {
              if (name === "commitTransaction") mayHaveCommitted.add(connection);
              const releasing = name === "releaseConnection";
              const atRisk = !releasing || mayHaveCommitted.delete(connection);
              try {
                const result = await value.call(inner, connection);
                const request = requestOutcome.getStore();
                if (request && name === "commitTransaction") request.committed = true;
                return result;
              } catch (failure) {
                if (name === "rollbackTransaction") mayHaveCommitted.add(connection);
                throw atRisk ? outcomeUnknown(failure) : failure;
              }
            };
          },
        }) as Driver;
      };
    },
  });
}

/** The rejection filters run first. Preserve Nest's client errors and keep internal diagnostics in the log. */
@Catch()
export class InfrastructureFilter extends BaseExceptionFilter {
  catch(failure: unknown, host: ArgumentsHost) {
    if (host.getType() !== "http") return super.catch(failure, host);
    const verdict = classifyFailure(failure);
    if (verdict) return answerUnavailable(verdict, host);
    if (failure instanceof HttpException && failure.getStatus() < 500) return super.catch(failure, host);

    const response = host.switchToHttp().getResponse<Response>();
    if (failure instanceof Error && !(failure instanceof HttpException)) {
      const code = failure.message.split(":", 1)[0];
      switch (code) {
        case "SPP_REQUEST_ALREADY_COMPLETED":
        case "PERSISTENCE_VERSION_CONFLICT":
        case "PERSISTENCE_NOT_FOUND":
        case "QUANTUM_TRANSFER_INVALID_AMOUNT":
        case "QUANTUM_AMOUNT_ARITHMETIC":
        case "QUANTUM_AMOUNT_SCALE":
          response.status(400).json({ error: code });
          return;
      }
    }
    answerInternal(failure, host);
  }
}

export function answerInternal(failure: unknown, host: ArgumentsHost): void {
  console.error("Request failed with an internal error", failure);
  host.switchToHttp().getResponse<Response>().status(500).json({ error: "INTERNAL_ERROR" });
}

/**
 * The 503 answer of a recognised failure, on the envelope route ({error, detail, retry}) or the REST route
 * (problem+json with code and retry). The rejection filters use it for a rejection whose outcome is unknown.
 */
export function answerUnavailable(verdict: FailureVerdict, host: ArgumentsHost) {
  const http = host.switchToHttp();
  const request = http.getRequest<Request>();
  const response = http.getResponse<Response>();
  // One line, no message, for reconciliation: nothing else logs the failure once it is answered here.
  console.warn(`Request answered 503 ${verdict.code} (${verdict.evidence.constructor?.name ?? "Error"})`);
  response.status(503).setHeader("Retry-After", "1");
  if (request.path.startsWith("/api/")) {
    response.json({ error: verdict.code, detail: verdict.detail, retry: "same-request-key" });
    return;
  }
  response.type("application/problem+json").json({
    type: "about:blank",
    title: "Service unavailable",
    status: 503,
    detail: verdict.detail,
    instance: request.path,
    code: verdict.code,
    retry: "same-request-key",
  });
}
