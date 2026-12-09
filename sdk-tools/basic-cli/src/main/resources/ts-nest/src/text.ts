import { decimal, DecimalValue, type Decimal } from "./decimal";
import { Rejection } from "./problem";
import { ibm037Ranks } from "./ibm037";
import { rememberStorageIdentity, storageIdentity } from "./wire";

const isDigital = (value: string | null) =>
  value !== null && /^-?[0-9]+(?:\.[0-9]+)?$(?![\s\S])/.test(value);
const isAsciiDigits = (value: string | null) =>
  value !== null && /^[0-9]+$(?![\s\S])/.test(value);

export const textFact = {
  isDigital,
  isAsciiDigits,
  length: (value: string | null) => decimal(Array.from(value ?? "").length),
  number(value: string | null) {
    if (value === null || !isDigital(value))
      throw new Rejection("SPP_TEXT_NOT_NUMBER");
    return decimal(value);
  },
  parseUnsignedInteger(value: string | null) {
    if (value === null || !isAsciiDigits(value))
      throw new Rejection("QUANTUM_AMOUNT_ARITHMETIC");
    return decimal(value);
  },
};

export function concat(left: unknown, right: unknown) {
  const text = (value: unknown) =>
    DecimalValue.isDecimal(value) ? value.toFixed() : String(value ?? "");
  return text(left) + text(right);
}

export function equalsAsciiIgnoreCase(
  left: string | null,
  right: string | null,
) {
  const fold = (value: string | null) =>
    value?.replace(/[A-Z]/g, (letter) => letter.toLowerCase());
  return fold(left) === fold(right);
}

export function compareText(
  left: string | null,
  right: string | null,
  ebcdic = false,
) {
  if (left === null || right === null) throw new Rejection("SPP_TEXT_NULL");
  const first = Array.from(left);
  const second = Array.from(right);
  const rank = (character: string) => {
    const codePoint = character.codePointAt(0)!;
    if (!ebcdic) return codePoint;
    const encoded = ibm037Ranks[codePoint];
    return encoded !== undefined && encoded >= 0 ? encoded : 256 + codePoint;
  };
  for (let index = 0; index < Math.max(first.length, second.length); index++) {
    const difference = rank(first[index] ?? " ") - rank(second[index] ?? " ");
    if (difference !== 0) return difference;
  }
  return 0;
}

function index(value: Decimal | null) {
  if (
    value === null ||
    !value.isInteger() ||
    value.lt(0) ||
    value.gt(2147483647)
  )
    throw new Rejection("SPP_TEXT_RANGE");
  return value.toNumber();
}

export function textAt(value: string | null, at: Decimal | null) {
  const point = Array.from(value ?? "")[index(at)];
  if (point === undefined) throw new Rejection("SPP_TEXT_RANGE");
  return point;
}

export function textSlice(
  value: string | null,
  from: Decimal | null,
  to: Decimal | null,
) {
  const points = Array.from(value ?? "");
  const start = from === null ? 0 : index(from);
  const end = to === null ? points.length : index(to);
  if (start > end || end > points.length) throw new Rejection("SPP_TEXT_RANGE");
  return points.slice(start, end).join("");
}

export function includesFact(
  whole: string | readonly unknown[] | null,
  part: unknown,
) {
  if (Array.isArray(whole))
    return whole.some((value) =>
      DecimalValue.isDecimal(value) && DecimalValue.isDecimal(part)
        ? value.eq(part)
        : value === part,
    );
  return (typeof whole === "string" ? whole : "").includes(String(part ?? ""));
}

export function matchesBlank(
  value: string | null,
  readNull: boolean,
  readEmpty: boolean,
  readSpaces: boolean,
) {
  if (value === null) return readNull;
  if (value === "") return readEmpty;
  return readSpaces && !/[^ ]/.test(value);
}

export function canonicalBlank(
  value: string | null,
  readNull: boolean,
  readEmpty: boolean,
  readSpaces: boolean,
  canonical: string,
) {
  return matchesBlank(value, readNull, readEmpty, readSpaces)
    ? canonical
    : value;
}

export function appendFact<T>(values: T[] | null, item: T | null): T[] {
  if (values === null || item === null)
    throw new Rejection("PARTICIPANT_APPEND_REQUIRES_VALUES");
  return [...values, item];
}

export function hydrateFacts<T>(target: T[], source: T[] | null) {
  if (source === null || target === source) return;
  const next = source.map((value, index) => {
    const existing = target[index];
    if (
      existing &&
      value &&
      typeof existing === "object" &&
      typeof value === "object" &&
      !DecimalValue.isDecimal(existing)
    ) {
      rememberStorageIdentity(existing, storageIdentity(value));
      return Object.assign(existing, value);
    }
    return value;
  });
  target.length = 0;
  for (const item of next) target.push(item);
}

export function sameScalar(left: unknown, right: unknown): boolean {
  return left === right;
}

// Match the Spring JDBC representation for ordinary text containing COBOL LOW-VALUES.
export function encodeStoredText(value: string): string;
export function encodeStoredText(value: string | null): string | null;
export function encodeStoredText(value: string | null): string | null {
  return value === null
    ? null
    : value
        .replaceAll("\uE001", "\uE0011")
        .replaceAll("\uE000", "\uE0010")
        .replaceAll("\0", "\uE000");
}

export function decodeStoredText(value: string): string;
export function decodeStoredText(value: string | null): string | null;
export function decodeStoredText(value: string | null): string | null {
  return value === null
    ? null
    : value
        .replaceAll("\uE000", "\0")
        .replaceAll("\uE0010", "\uE000")
        .replaceAll("\uE0011", "\uE001");
}
