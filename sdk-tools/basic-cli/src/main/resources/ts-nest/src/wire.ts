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

export function inputAt(value: unknown, path: readonly string[]): unknown {
  for (const key of path) {
    if (
      value === null ||
      typeof value !== "object" ||
      !Object.hasOwn(value, key)
    )
      return undefined;
    value = (value as Input)[key];
  }
  return value;
}

export function inputList<T>(
  value: unknown,
  decode: (item: unknown) => T | null,
): T[] {
  if (value == null) return [];
  if (!Array.isArray(value)) throw new Rejection("INVALID_REQUEST");
  return value.map(decode).filter((item): item is T => item !== null);
}

export function wireFact(value: unknown): unknown {
  if (DecimalValue.isDecimal(value)) return wireNumber(value);
  if (Array.isArray(value)) return value.map(wireFact);
  if (value !== null && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([name, fact]) => [name, wireFact(fact)]),
    );
  }
  return value;
}

export function projectReply(
  entries: ReadonlyArray<readonly [readonly string[], unknown]>,
) {
  const reply: Record<string, unknown> = Object.create(null);
  for (const [path, value] of entries) {
    if (value == null) continue;
    let owner = reply;
    for (const segment of path.slice(0, -1)) {
      const child = owner[segment];
      if (child === undefined) owner[segment] = Object.create(null);
      else if (child === null || typeof child !== "object")
        throw new Error("Conflicting APP response paths");
      owner = owner[segment] as Record<string, unknown>;
    }
    owner[path[path.length - 1]] = wireFact(value);
  }
  return reply;
}
