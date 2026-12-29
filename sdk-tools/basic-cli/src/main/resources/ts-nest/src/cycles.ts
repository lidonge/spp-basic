import { ArgumentsHost, Catch, ExceptionFilter } from "@nestjs/common";
import type { Request, Response } from "express";
import { answerUnavailable, classifyFailure } from "./infrastructure";

// Emitted only for a domain where a model lies on a reference cycle of its participant facts. While
// a scenario runs, a.peer = b; b.peer = a is allowed. A reply cuts the cycle where it closes, as on
// the native and Spring targets: written depth first, a fact whose value is an object already on the
// current output path is left out (an element that is such an object is left out of its list); an
// object reached twice on different paths is written in full both times. The generated controllers
// call cutCycles only for scenarios whose participants can reach a cycle. A stored participant is a
// tree and cutting would lose facts: requireAcyclic refuses it inside the transaction with
// PARTICIPANT_REFERENCE_CYCLE (status 500); the generated storage calls it only for columns whose
// model can reach a cycle.

export const REFERENCE_CYCLE = "PARTICIPANT_REFERENCE_CYCLE";

export class ReferenceCycle extends Error {
  readonly code = REFERENCE_CYCLE;

  constructor() {
    super(REFERENCE_CYCLE);
  }
}

// Models and lists; a decimal, a date or any other class instance is a value.
function walked(value: unknown): value is Record<string, unknown> | unknown[] {
  if (Array.isArray(value)) return true;
  if (value === null || typeof value !== "object") return false;
  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function closes(value: unknown, path: unknown[]): boolean {
  if (!walked(value)) return false;
  if (path.includes(value)) return true;
  path.push(value);
  const items = Array.isArray(value) ? value : Object.values(value);
  const found = items.some((item) => closes(item, path));
  path.pop();
  return found;
}

function cut(value: unknown, path: unknown[]): unknown {
  if (!walked(value)) return value;
  path.push(value);
  let written: unknown;
  if (Array.isArray(value)) {
    written = value
      .filter((item) => !(walked(item) && path.includes(item)))
      .map((item) => cut(item, path));
  } else {
    const facts: Record<string, unknown> = {};
    for (const [name, fact] of Object.entries(value))
      if (!(walked(fact) && path.includes(fact))) facts[name] = cut(fact, path);
    written = facts;
  }
  path.pop();
  return written;
}

/** The value as a reply writes it: unchanged unless a fact refers back to an object on its path. */
export function cutCycles<T>(value: T): T {
  return closes(value, []) ? (cut(value, []) as T) : value;
}

/** The value, unless a fact refers back to an object on its path (then ReferenceCycle). */
export function requireAcyclic<T>(value: T): T {
  if (closes(value, [])) throw new ReferenceCycle();
  return value;
}

/** Envelope routes (/api/...) answer {"error": code}, resource routes a problem detail; status 500. */
@Catch(ReferenceCycle)
export class ReferenceCycleFilter implements ExceptionFilter {
  catch(error: ReferenceCycle, host: ArgumentsHost) {
    const verdict = classifyFailure(error);
    if (verdict) return answerUnavailable(verdict, host);
    const http = host.switchToHttp();
    const response = http.getResponse<Response>();
    if (http.getRequest<Request>().path.startsWith("/api/")) {
      response.status(500).json({ error: REFERENCE_CYCLE });
      return;
    }
    response.status(500).type("application/problem+json").json({
      type: "about:blank",
      title: "Participant not stored",
      status: 500,
      detail: REFERENCE_CYCLE,
      code: REFERENCE_CYCLE,
    });
  }
}
