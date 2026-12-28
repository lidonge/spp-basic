import { ArgumentsHost, Catch, ExceptionFilter, RequestMethod, type Type } from "@nestjs/common";
import { METHOD_METADATA, PATH_METADATA } from "@nestjs/common/constants";
import type { ErrorRequestHandler, Request, Response } from "express";
import { answerInternal, answerUnavailable, classifyFailure, OUTCOME_UNKNOWN } from "./infrastructure";

type FailureDetails = Partial<{
  phase: string;
  attribute: string;
  actualValue: string;
  minimum: string;
  maximum: string;
}>;

export class Rejection extends Error {
  constructor(readonly code: string, readonly details: FailureDetails = {}) {
    super(code);
  }
}

/** A malformed input precedes business rejection mapping, even for a business code of the same name. */
export class MalformedRequest extends Rejection {
  constructor() { super("MALFORMED_REQUEST"); }
}

/** Shared readers also decode stored facts. Only input conversion is a malformed request. */
export function decodeRequest<T>(read: () => T): T {
  try {
    return read();
  } catch (error) {
    if (error instanceof Rejection && error.code === "INVALID_REQUEST") throw new MalformedRequest();
    throw error;
  }
}

/** A declared check rejection has a known business outcome. */
export class CheckRejection extends Rejection {}

/** Produced by Settlement when the net movement would cross a bound. */
export class QuantumBoundRejection extends Rejection {
  constructor(details: FailureDetails) {
    super("QUANTUM_BOUND_REJECTED", details);
  }
}

class EnvelopeRejection extends Rejection {
  constructor(rejection: Rejection, readonly participants: unknown) {
    super(rejection.code, rejection.details);
    this.cause = rejection;
  }
}

export async function withEnvelopeParticipants<T>(
  dispatch: () => Promise<T>,
  participants: () => unknown,
): Promise<T> {
  try {
    return await dispatch();
  } catch (error) {
    if (error instanceof Rejection)
      throw new EnvelopeRejection(error, participants());
    throw error;
  }
}

/**
 * A rejection raised after the work may have been applied (the transaction outcome is unknown) is not a business
 * answer: 503 SPP_OUTCOME_UNKNOWN with Retry-After, like any other unknown outcome. Check this before
 * separating runtime invariants from the rejections carried by the same transaction machinery.
 */
function answerFailure(error: Rejection, host: ArgumentsHost): boolean {
  const verdict = classifyFailure(error);
  if (verdict?.code === OUTCOME_UNKNOWN) {
    answerUnavailable(verdict, host);
    return true;
  }
  const original = error instanceof EnvelopeRejection ? error.cause : error;
  if (original instanceof CheckRejection) return false;
  switch (error.code) {
    case "LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE":
    case "MEMBER_SHARED_WITHOUT_GLOBAL_KEY":
    case "MEMBER_TRANSACTION_REQUIRED":
    case "PERSISTENCE_READ_REVISION_REQUIRED":
      answerInternal(original, host);
      return true;
    default:
      return false;
  }
}

function sendProblem(response: Response, instance: string, status: number, code: string) {
  response.status(status).type("application/problem+json").json({
    type: "about:blank",
    title: "Business rejection",
    status,
    detail: code,
    instance,
    code,
  });
}

// Express parses JSON before Nest selects a controller. Only an active envelope POST
// receives an envelope, since an APP domain can also be named "api".
export function malformedJson(envelopes: Type[]): ErrorRequestHandler {
  return (error, request, response, next) => {
    if (error.type !== "entity.parse.failed") return next(error);
    if (request.method === "POST" && request.path.toLowerCase().startsWith("/api/")) {
      const path = request.path.replace(/\/$/, "").toLowerCase();
      const envelope = envelopes.some(controller => {
        const prefix = Reflect.getMetadata(PATH_METADATA, controller);
        return Object.getOwnPropertyNames(controller.prototype).some(name => {
          const handler = controller.prototype[name];
          if (Reflect.getMetadata(METHOD_METADATA, handler) !== RequestMethod.POST) return false;
          const route = Reflect.getMetadata(PATH_METADATA, handler);
          return path === `/${prefix}/${route}`.toLowerCase();
        });
      });
      if (envelope) {
        response.statusCode = 400;
        response.json({ error: "MALFORMED_REQUEST" });
        return;
      }
    }
    sendProblem(response, request.path, 400, "MALFORMED_REQUEST");
  };
}

@Catch(Rejection)
export class ProblemFilter implements ExceptionFilter {
  constructor(
    private readonly statuses: Record<string, number>,
    private readonly fallback = 0,
  ) {}

  catch(error: Rejection, host: ArgumentsHost) {
    if (answerFailure(error, host)) return;
    const { code } = error;
    // A decoding failure precedes business rejection mapping, including an APP fallback.
    const status =
      error instanceof MalformedRequest ? 400 : (this.statuses[code] ?? this.defaultStatus(code));
    const http = host.switchToHttp();
    sendProblem(http.getResponse<Response>(), http.getRequest<Request>().path, status, code);
  }

  private defaultStatus(code: string): number {
    if (this.fallback) return this.fallback;
    if (code === "PERSISTENCE_NOT_FOUND") return 400;
    if (code === "PARTICIPANT_NOT_IDENTIFIED" || code.endsWith("_NOT_FOUND"))
      return 404;
    if (
      code.endsWith("_ALREADY_EXISTS") ||
      code.endsWith("_REUSED") ||
      code.includes("STALE") ||
      code === "REQUEST_IN_PROGRESS" ||
      code === "REQUEST_RECOVERY_REQUIRED"
    )
      return 409;
    return 400;
  }
}

@Catch(Rejection)
export class EnvelopeFilter implements ExceptionFilter {
  catch(error: Rejection, host: ArgumentsHost) {
    if (answerFailure(error, host)) return;
    const body = error instanceof EnvelopeRejection
      ? {
          error: error.code,
          participants: error.participants,
          result: { technicalStatus: null },
          replayed: false,
        }
      : { error: error.code };
    host
      .switchToHttp()
      .getResponse<Response>()
      .status(400)
      .json(body);
  }
}
