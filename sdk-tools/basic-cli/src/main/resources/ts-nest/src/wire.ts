import { DecimalValue, type Decimal } from "./decimal";
import { Rejection } from "./problem";

export type Input = Readonly<Record<string, unknown>>;

export function inputObject(value: unknown): Input {
  if (value == null) return {};
  if (typeof value !== "object" || Array.isArray(value))
    throw new Rejection("INVALID_REQUEST");
  return value as Input;
}

// Node 22 supplies the original number token to the JSON reviver.
export function preserveNumber(
  _key: string,
  value: unknown,
  context?: { source?: string },
): unknown {
  return typeof value === "number" ? (context?.source ?? value) : value;
}

const rawJson = (JSON as typeof JSON & { rawJSON(value: string): object })
  .rawJSON;
export function wireNumber(value: Decimal | null) {
  return value === null ? null : rawJson(value.toString());
}

export function wireParticipant<T extends object>(value: T) {
  return Object.fromEntries(
    Object.entries(value).map(([name, fact]) => [
      name,
      DecimalValue.isDecimal(fact) ? wireNumber(fact) : fact,
    ]),
  );
}
