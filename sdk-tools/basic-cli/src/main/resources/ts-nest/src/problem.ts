import { ArgumentsHost, Catch, ExceptionFilter } from "@nestjs/common";
import type { Response } from "express";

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

/** Produced by Settlement when the net movement would cross a bound. */
export class QuantumBoundRejection extends Rejection {
  constructor(details: FailureDetails) {
    super("QUANTUM_BOUND_REJECTED", details);
  }
}

@Catch(Rejection)
export class ProblemFilter implements ExceptionFilter {
  constructor(
    private readonly statuses: Record<string, number>,
    private readonly fallback = 0,
  ) {}

  catch(error: Rejection, host: ArgumentsHost) {
    const { code } = error;
    const status = this.statuses[code] ?? this.defaultStatus(code);
    host
      .switchToHttp()
      .getResponse<Response>()
      .status(status)
      .type("application/problem+json")
      .json({
        type: "about:blank",
        title: "Business rejection",
        status,
        detail: code,
        code,
      });
  }

  private defaultStatus(code: string): number {
    if (this.fallback) return this.fallback;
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
    if (
      code.startsWith("INVALID_") ||
      code.endsWith("_REQUIRED") ||
      code === "MALFORMED_REQUEST"
    )
      return 400;
    return 422;
  }
}

@Catch(Rejection)
export class EnvelopeFilter implements ExceptionFilter {
  catch(error: Rejection, host: ArgumentsHost) {
    host
      .switchToHttp()
      .getResponse<Response>()
      .status(400)
      .json({ error: error.code });
  }
}
