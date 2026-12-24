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
    return 400;
  }
}

@Catch(Rejection)
export class EnvelopeFilter implements ExceptionFilter {
  catch(error: Rejection, host: ArgumentsHost) {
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
