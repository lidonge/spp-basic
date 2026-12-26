import { DecimalValue, type Decimal } from "./decimal";
import { MalformedRequest, Rejection } from "./problem";

export type Input = Readonly<Record<string, unknown>>;

// A null-prototype copy: a business field named constructor, toString or valueOf reads as absent, not as the
// inherited Object.prototype member.
export function inputObject(value: unknown): Input {
  if (value == null) return Object.create(null) as Input;
  if (typeof value !== "object" || Array.isArray(value))
    throw new Rejection("INVALID_REQUEST");
  return Object.assign(Object.create(null), value) as Input;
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
  keepNull: true,
): Array<T | null>;
export function inputList<T>(
  value: unknown,
  decode: (item: unknown) => T | null,
  keepNull?: false,
  request?: boolean,
): T[];
export function inputList<T>(
  value: unknown,
  decode: (item: unknown) => T | null,
  keepNull = false,
  request = false,
): Array<T | null> {
  if (value == null) return [];
  if (!Array.isArray(value)) throw new Rejection("INVALID_REQUEST");
  const items = value.map((item) => {
    if (request && !keepNull && item === null) throw new MalformedRequest();
    return decode(item);
  });
  return keepNull ? items : items.filter((item) => item !== null);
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

// Confirmation belongs to the participant instance and never comes from input.
const identified = new WeakSet<object>();

export function confirmIdentity(participant: object, found: boolean) {
  if (found) identified.add(participant);
  else identified.delete(participant);
}

export function isIdentified(participant: object | null | undefined) {
  return participant != null && identified.has(participant);
}

export function sameFacts(left: unknown, right: unknown): boolean {
  if (left === right) return true;
  if (DecimalValue.isDecimal(left) && DecimalValue.isDecimal(right))
    return left.eq(right);
  if (Array.isArray(left) && Array.isArray(right))
    return (
      left.length === right.length &&
      left.every((value, index) => sameFacts(value, right[index]))
    );
  if (
    !left ||
    !right ||
    typeof left !== "object" ||
    typeof right !== "object" ||
    Array.isArray(left) ||
    Array.isArray(right) ||
    DecimalValue.isDecimal(left) ||
    DecimalValue.isDecimal(right)
  )
    return false;
  const keys = Object.keys(left);
  return (
    keys.length === Object.keys(right).length &&
    keys.every(
      (key) =>
        Object.hasOwn(right, key) &&
        sameFacts((left as Input)[key], (right as Input)[key]),
    )
  );
}

export function sameIdentity(
  left: unknown,
  right: unknown,
  paths: readonly string[],
) {
  return paths.every((path) => {
    const segments = path.split(".");
    const key = inputAt(left, segments);
    return key != null && sameFacts(key, inputAt(right, segments));
  });
}

const storageIdentities = new WeakMap<object, string>();

export interface StorageRevision {
  key: string;
  revision: string;
  versions?: Readonly<Record<string, string | number | null>>;
}

const storageRevisions = new WeakMap<object, StorageRevision>();

export function storageRevision(value: object): StorageRevision | null {
  return storageRevisions.get(value) ?? null;
}

export function rememberStorageRevision(
  value: object,
  revision: StorageRevision | null,
) {
  if (revision === null) storageRevisions.delete(value);
  else storageRevisions.set(value, revision);
}

export function storageIdentity(value: object): string | null {
  return storageIdentities.get(value) ?? null;
}

export function rememberStorageIdentity(
  value: object,
  identity: string | null,
) {
  if (identity === null) storageIdentities.delete(value);
  else storageIdentities.set(value, identity);
}

// Restore in place so aliases and role views keep pointing at the original facts.
export function checkpointParticipants(participants: readonly unknown[]) {
  const snapshots = new Map<object, {
    facts: Record<string, unknown>;
    length: number | null;
    identified: boolean;
    revision: StorageRevision | null;
    identity: string | null;
  }>();
  function capture(value: unknown) {
    if (
      typeof value !== "object" ||
      value === null ||
      DecimalValue.isDecimal(value) ||
      snapshots.has(value)
    )
      return;
    const facts = { ...value };
    snapshots.set(value, {
      facts,
      length: Array.isArray(value) ? value.length : null,
      identified: isIdentified(value),
      revision: storageRevision(value),
      identity: storageIdentity(value),
    });
    for (const fact of Object.values(facts)) capture(fact);
  }
  participants.forEach(capture);
  return () => {
    for (const [value, snapshot] of snapshots) {
      for (const key of Object.keys(value)) {
        if (!Object.hasOwn(snapshot.facts, key))
          delete (value as Record<string, unknown>)[key];
      }
      if (Array.isArray(value)) value.length = snapshot.length!;
      Object.assign(value, snapshot.facts);
      confirmIdentity(value, snapshot.identified);
      rememberStorageRevision(value, snapshot.revision);
      rememberStorageIdentity(value, snapshot.identity);
    }
  };
}

export function writeStoredJson(value: unknown): string {
  return JSON.stringify(value, (_key, fact: unknown) => {
    if (fact === null || typeof fact !== "object") return fact;
    const identity = storageIdentity(fact);
    return identity === null ? fact : { ...fact, sppStorageIdentity: identity };
  });
}

export function readStoredJson<T>(
  value: string,
  decode: (input: unknown) => T,
): T {
  return readStoredFact(JSON.parse(value), decode);
}

export function readStoredFact<T>(
  input: unknown,
  decode: (input: unknown) => T,
): T {
  const decoded = decode(input);
  restoreStoredFacts(decoded, input);
  return decoded;
}

function restoreStoredFacts(decoded: unknown, input: unknown) {
  if (
    decoded === null ||
    typeof decoded !== "object" ||
    input === null ||
    typeof input !== "object" ||
    DecimalValue.isDecimal(decoded)
  )
    return;
  const stored = input as Input;
  if (typeof stored.sppStorageIdentity === "string")
    rememberStorageIdentity(decoded, stored.sppStorageIdentity);
  if (
    Object.hasOwn(decoded, "resultInfo") &&
    stored.resultInfo &&
    typeof stored.resultInfo === "object"
  )
    Reflect.set(decoded, "resultInfo", stored.resultInfo);
  for (const [key, fact] of Object.entries(decoded))
    restoreStoredFacts(fact, (input as Input)[key]);
}

export function copyFacts<T>(value: T): T {
  const seen = new WeakMap<object, object>();
  function copy(fact: unknown): unknown {
    if (
      fact === null ||
      typeof fact !== "object" ||
      DecimalValue.isDecimal(fact)
    )
      return fact;
    const existing = seen.get(fact);
    if (existing) return existing;
    const result = Array.isArray(fact) ? [] : {};
    seen.set(fact, result);
    for (const [key, child] of Object.entries(fact))
      Reflect.set(result, key, copy(child));
    rememberStorageIdentity(result, storageIdentity(fact));
    return result;
  }
  return copy(value) as T;
}

export function mergeProviderCollection<T extends object, R extends object>(
  participants: T[],
  returned: R[],
  paths: readonly string[],
  existingOnly: boolean,
  create: () => T,
  merge: (target: T, source: R) => void,
) {
  const key = (value: unknown) =>
    JSON.stringify(paths.map((path) => inputAt(value, path.split("."))));
  const byKey = new Map<string, T>();
  for (const participant of participants) {
    const identity = key(participant);
    if (byKey.has(identity))
      throw new Rejection("LOCAL_COLLECTION_IDENTITY_DUPLICATE");
    byKey.set(identity, participant);
  }
  const seen = new Set<string>();
  const output: T[] = [];
  for (const source of returned) {
    const identity = key(source);
    if (seen.has(identity))
      throw new Rejection("LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE");
    seen.add(identity);
    const target = byKey.get(identity) ?? (existingOnly ? null : create());
    if (target === null) continue;
    merge(target, source);
    confirmIdentity(target, isIdentified(source));
    output.push(target);
  }
  if (!existingOnly) {
    participants.length = 0;
    participants.push(...output);
  }
}

type LocalizedFact =
  | readonly [value: unknown, enumName: string | null, scale: number | null]
  | null;

export function renderLocalized(
  language: string | undefined,
  fallback: string,
  translations: Readonly<Record<string, Readonly<Record<string, string>>>>,
  key: string | null,
  facts: Readonly<Record<string, LocalizedFact>>,
  source: LocalizedFact,
): string | null {
  const preferences = (language ?? "")
    .split(",")
    .map((part) => {
      const [tag, weight] = part
        .trim()
        .replaceAll("_", "-")
        .toLowerCase()
        .split(";");
      return {
        tag,
        weight:
          weight === undefined ? 1 : Number(weight.trim().replace(/^q=/, "")),
      };
    })
    .filter(({ weight }) => weight > 0 && weight <= 1)
    .sort((left, right) => right.weight - left.weight);
  const locales = Object.keys(translations);
  let selected: string | undefined;
  for (const { tag } of preferences) {
    let candidate = tag;
    while (candidate && candidate !== "*") {
      selected = locales.find((locale) => locale.toLowerCase() === candidate);
      if (selected) break;
      candidate = candidate.includes("-")
        ? candidate.slice(0, candidate.lastIndexOf("-"))
        : "";
    }
    if (selected) break;
  }
  const words = translations[selected ?? fallback];
  const display = (fact: LocalizedFact | undefined) => {
    if (!fact || fact[0] == null) return null;
    const [value, enumName, scale] = fact;
    if (enumName) return words[enumName + "." + String(value)] ?? String(value);
    if (DecimalValue.isDecimal(value))
      return scale === null ? value.toFixed() : value.toFixed(scale);
    return String(value);
  };
  if (key === null) return display(source);
  return (words[key] ?? key).replace(
    /\{([A-Za-z_][A-Za-z_0-9]*)}/g,
    (_match, field: string) => display(facts[field]) ?? "",
  );
}
