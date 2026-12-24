import { decimal, type Decimal } from "./decimal";
import { Rejection } from "./problem";
import { projectReply as wireReply, storageIdentity, wireFact as wireValue } from "./wire";

// DateTime: an instant in UTC as whole epoch milliseconds (a plain number), from 0001-01-01T00:00:00.000Z to
// 9999-12-31T23:59:59.999Z. JSON in and out is always text, YYYY-MM-DDTHH:MM:SS(.S{1,3})?Z in and
// YYYY-MM-DDTHH:MM:SS.SSSZ out; storage is TIMESTAMP(3) WITH TIME ZONE written as UTC text and read back as epoch
// milliseconds computed by the database. Nothing here uses Date.parse or the process time zone.
type Unit = "days" | "hours" | "minutes" | "seconds";
type Quantity = { count: Decimal; unit: Unit };
type Span = { from: number; to: number };
const unitMillis: Record<Unit, bigint> = { days: 86_400_000n, hours: 3_600_000n, minutes: 60_000n, seconds: 1_000n };
const minMillis = -62_135_596_800_000;
const maxMillis = 253_402_300_799_999;
const form = /^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\.([0-9]{1,3}))?Z$/;

function leap(year: number) {
  return year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
}

function monthLength(year: number, month: number) {
  if (month === 2) return leap(year) ? 29 : 28;
  return [4, 6, 9, 11].includes(month) ? 30 : 31;
}

// Days from 1970-01-01 to y-m-d in the proleptic Gregorian calendar (civil-from-days, integer arithmetic only).
function epochDay(year: number, month: number, day: number) {
  const y = month <= 2 ? year - 1 : year;
  const era = Math.floor(y / 400);
  const yoe = y - era * 400;
  const doy = Math.floor((153 * (month + (month > 2 ? -3 : 9)) + 2) / 5) + day - 1;
  const doe = yoe * 365 + Math.floor(yoe / 4) - Math.floor(yoe / 100) + doy;
  return era * 146_097 + doe - 719_468;
}

function civil(days: number) {
  const z = days + 719_468;
  const era = Math.floor(z / 146_097);
  const doe = z - era * 146_097;
  const yoe = Math.floor((doe - Math.floor(doe / 1460) + Math.floor(doe / 36_524) - Math.floor(doe / 146_096)) / 365);
  const doy = doe - (365 * yoe + Math.floor(yoe / 4) - Math.floor(yoe / 100));
  const mp = Math.floor((5 * doy + 2) / 153);
  const day = doy - Math.floor((153 * mp + 2) / 5) + 1;
  const month = mp < 10 ? mp + 3 : mp - 9;
  return { year: yoe + era * 400 + (month <= 2 ? 1 : 0), month, day };
}

const pad = (value: number, width: number) => String(value).padStart(width, "0");

function checked(millis: number | bigint): number {
  const value = Number(millis);
  if (!Number.isSafeInteger(value) || value < minMillis || value > maxMillis) throw new Rejection("SPP_DATE_RANGE");
  return value;
}

function required(value: number | null): number {
  if (value === null || value === undefined) throw new Rejection("SPP_DATE_NULL");
  return value;
}

// DateTime(text): the strict UTC form; anything else rejects with SPP_DATETIME_INVALID.
export function parseInstant(text: string | null): number {
  if (text === null || text === undefined) throw new Rejection("SPP_DATE_NULL");
  const match = typeof text === "string" ? form.exec(text) : null;
  if (!match) throw new Rejection("SPP_DATETIME_INVALID");
  const [year, month, day, hour, minute, second] = match.slice(1, 7).map(Number);
  if (month < 1 || month > 12 || day < 1 || day > monthLength(Math.max(year, 1), month) || hour > 23 || minute > 59 || second > 59)
    throw new Rejection("SPP_DATETIME_INVALID");
  if (year < 1) throw new Rejection("SPP_DATE_RANGE");
  const millis = match[7] === undefined ? 0 : Number((match[7] + "00").slice(0, 3));
  return checked(((epochDay(year, month, day) * 86_400 + hour * 3600 + minute * 60 + second) * 1000) + millis);
}

// The output form, always 24 characters.
export function instantText(value: number): string {
  const days = Math.floor(value / 86_400_000);
  const inDay = value - days * 86_400_000;
  const { year, month, day } = civil(days);
  return (
    pad(year, 4) + "-" + pad(month, 2) + "-" + pad(day, 2) + "T" + pad(Math.floor(inDay / 3_600_000), 2) + ":" +
    pad(Math.floor(inDay / 60_000) % 60, 2) + ":" + pad(Math.floor(inDay / 1000) % 60, 2) + "." + pad(inDay % 1000, 3) + "Z"
  );
}

// A request fact: null, or the strict text.
export function inputInstant(value: unknown): number | null {
  if (value === null || value === undefined) return null;
  if (typeof value !== "string") throw new Rejection("SPP_DATETIME_INVALID");
  return parseInstant(value);
}

export function inputInstantList(value: unknown): Array<number | null> {
  if (value == null) return [];
  if (!Array.isArray(value)) throw new Rejection("INVALID_REQUEST");
  return value.map(inputInstant);
}

export function instantQuantity(count: Decimal | null, unit: Unit): Quantity {
  if (count === null) throw new Rejection("SPP_DATE_NULL");
  if (!count.isInteger() || count.lt("-9223372036854775808") || count.gt("9223372036854775807"))
    throw new Rejection("SPP_DATE_AMOUNT");
  return { count, unit };
}

export function shiftInstant(value: number | null, { count, unit }: Quantity, sign: 1 | -1): number {
  const start = required(value);
  return checked(BigInt(start) + BigInt(count.toFixed()) * unitMillis[unit] * BigInt(sign));
}

export function instantDifference(later: number | null, earlier: number | null): Span {
  const to = required(later);
  return { from: required(earlier), to };
}

// (later - earlier) / n unit: floor of the millisecond distance divided by n units (toward negative infinity), a
// Decimal like the result of the same Date operator.
export function divideInstants({ from, to }: Span, { count, unit }: Quantity): Decimal {
  if (!count.isPositive() || count.isZero()) throw new Rejection("SPP_DATE_AMOUNT");
  const divisor = BigInt(count.toFixed()) * unitMillis[unit];
  const distance = BigInt(to) - BigInt(from);
  let quotient = distance / divisor;
  if (distance % divisor !== 0n && distance < 0n) quotient -= 1n;
  return decimal(String(quotient));
}

export function compareInstants(left: number | null, right: number | null): number {
  return required(left) - required(right);
}

export function instantBetween(value: number | null, first: number | null, last: number | null) {
  return compareInstants(value, first) >= 0 && compareInstants(value, last) <= 0;
}

// t.date: the UTC calendar day, in the representation of a Date (YYYY-MM-DD).
export function instantDate(value: number | null): string {
  const { year, month, day } = civil(Math.floor(required(value) / 86_400_000));
  return pad(year, 4) + "-" + pad(month, 2) + "-" + pad(day, 2);
}

// DateTime(d): midnight UTC of a Date (YYYY-MM-DD).
export function instantOf(value: string | null): number {
  if (value === null || value === undefined) throw new Rejection("SPP_DATE_NULL");
  const [year, month, day] = value.split("-").map(Number);
  return checked(epochDay(year, month, day) * 86_400_000);
}

// Storage: written as UTC text, read as the epoch milliseconds the database computed (EXTRACT(EPOCH ...)).
export function writeInstantColumn(value: number | null): string | null {
  return value === null || value === undefined ? null : instantText(value);
}

export function readInstantColumn(value: unknown): number | null {
  if (value === null || value === undefined) return null;
  return checked(BigInt(String(value)));
}

// Stored facts (a JSON column: a participant array, a DateTime[] field) keep every instant as its text, as writeStoredJson
// in wire.ts does otherwise. Like the replies below this relies on one rule of the generated model: a fact that is a
// plain number is an instant (numbers are Decimal values, which serialise to text before this replacer sees them).
export function writeStoredInstantJson(value: unknown): string {
  return JSON.stringify(value, (_key, fact: unknown) => {
    if (typeof fact === "number") return instantText(fact);
    if (fact === null || typeof fact !== "object") return fact;
    const identity = storageIdentity(fact);
    return identity === null ? fact : { ...fact, sppStorageIdentity: identity };
  });
}

// An inline performer column: the plain JSON of the performer (no storage identity, as JSON.stringify writes it there),
// with every instant as its text. Same premise: a plain number among the facts is an instant.
export function writeInstantJson(value: unknown): string {
  return JSON.stringify(value, (_key, fact: unknown) => (typeof fact === "number" ? instantText(fact) : fact));
}

// Replies: every instant fact leaves as its text; everything else as the shared wire form. The same rule as above: a plain
// number among the facts is an instant (a guard test in basic-cli keeps every other kind of fact out of this path).
function instantFacts(value: unknown): unknown {
  if (typeof value === "number") return instantText(value);
  if (Array.isArray(value)) return value.map(instantFacts);
  const plain = value !== null && typeof value === "object"
    && [Object.prototype, null].includes(Object.getPrototypeOf(value));
  if (plain) {
    return Object.fromEntries(Object.entries(value as object).map(([name, fact]) => [name, instantFacts(fact)]));
  }
  return value;
}

export function wireFact(value: unknown): unknown {
  return wireValue(instantFacts(value));
}

export function projectReply(entries: ReadonlyArray<readonly [readonly string[], unknown]>) {
  return wireReply(entries.map(([path, value]) => [path, instantFacts(value)] as const));
}
