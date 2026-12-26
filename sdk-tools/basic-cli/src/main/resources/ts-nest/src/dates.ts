import { decimal, type Decimal } from "./decimal";
import { Rejection } from "./problem";

type Day = { year: number; month: number; day: number };
type Unit = "days" | "months" | "years";
type Quantity = { count: Decimal; unit: Unit };
type Span = { from: Day; to: Day };
const yearLimit = 999_999_999;

function leap(year: number) {
  return year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
}

function monthLength(year: number, month: number) {
  if (month === 2) return leap(year) ? 29 : 28;
  return [4, 6, 9, 11].includes(month) ? 30 : 31;
}

function iso({ year, month, day }: Day) {
  const yearDigits = String(Math.abs(year)).padStart(4, "0");
  const prefix = year < 0 ? "-" : year > 9999 ? "+" : "";
  return (
    prefix +
    yearDigits +
    "-" +
    String(month).padStart(2, "0") +
    "-" +
    String(day).padStart(2, "0")
  );
}

function parse(value: unknown): Day {
  const match =
    typeof value === "string" && /^([+-]?\d{4,9})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) throw new Rejection("INVALID_REQUEST");
  const [year, month, day] = match.slice(1).map(Number);
  if (month < 1 || month > 12 || day < 1 || day > monthLength(year, month))
    throw new Rejection("INVALID_REQUEST");
  return { year, month, day };
}

/** A Date of a request: null stays empty; anything but a text YYYY-MM-DD of a real calendar day is SPP_DATE_INVALID. */
export function inputDate(value: unknown): string | null {
  if (value == null) return null;
  const match = typeof value === "string" && /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) throw new Rejection("SPP_DATE_INVALID");
  const [year, month, day] = match.slice(1).map(Number);
  if (month < 1 || month > 12 || day < 1 || day > monthLength(year, month))
    throw new Rejection("SPP_DATE_INVALID");
  return value as string;
}

export function readDateColumn(value: string): string {
  const bc = value.endsWith(" BC");
  const [year, month, day] = (bc ? value.slice(0, -3) : value)
    .split("-")
    .map(Number);
  return iso({ year: bc ? 1 - year : year, month, day });
}

export function writeDateColumn(value: string | null): string | null {
  if (value == null) return null;
  const { year, month, day } = parse(value);
  const output = iso({ year: year < 1 ? 1 - year : year, month, day }).replace(
    /^\+/,
    "",
  );
  return year < 1 ? output + " BC" : output;
}

function required(value: string | null): Day {
  if (value === null) throw new Rejection("SPP_DATE_NULL");
  return parse(value);
}

// Number of days before a year, relative to 0000-01-01 in the proleptic Gregorian calendar.
function yearStartDay(year: number) {
  return (
    365 * year +
    Math.floor((year + 3) / 4) -
    Math.floor((year + 99) / 100) +
    Math.floor((year + 399) / 400)
  );
}

function epoch({ year, month, day }: Day) {
  let result = yearStartDay(year) + day - 1;
  for (let index = 1; index < month; index++)
    result += monthLength(year, index);
  return result;
}

function fromEpoch(day: number): Day {
  let year = Math.floor(day / 365.2425);
  while (yearStartDay(year) > day) year--;
  while (yearStartDay(year + 1) <= day) year++;
  let remaining = day - yearStartDay(year);
  let month = 1;
  while (remaining >= monthLength(year, month)) {
    remaining -= monthLength(year, month);
    month++;
  }
  return { year, month, day: remaining + 1 };
}

export function dateQuantity(count: Decimal | null, unit: Unit): Quantity {
  if (count === null) throw new Rejection("SPP_DATE_NULL");
  if (
    !count.isInteger() ||
    count.lt("-9223372036854775808") ||
    count.gt("9223372036854775807")
  )
    throw new Rejection("SPP_DATE_AMOUNT");
  return { count, unit };
}

export function shiftDate(
  value: string | null,
  quantity: Quantity,
  sign: 1 | -1,
): string {
  const date = required(value);
  const { count, unit } = quantity;
  if (count.abs().gt(730_485_000_000)) throw new Rejection("SPP_DATE_RANGE");
  const amount = count.toNumber() * sign;
  if (unit === "days") {
    const result = epoch(date) + amount;
    if (
      result < yearStartDay(-yearLimit) ||
      result >= yearStartDay(yearLimit + 1)
    )
      throw new Rejection("SPP_DATE_RANGE");
    return iso(fromEpoch(result));
  }
  const months =
    date.year * 12 + date.month - 1 + amount * (unit === "years" ? 12 : 1);
  const year = Math.floor(months / 12);
  if (Math.abs(year) > yearLimit) throw new Rejection("SPP_DATE_RANGE");
  const month = months - year * 12 + 1;
  return iso({
    year,
    month,
    day: Math.min(date.day, monthLength(year, month)),
  });
}

export function dateDifference(
  later: string | null,
  earlier: string | null,
): Span {
  const to = required(later);
  return { from: required(earlier), to };
}

export function divideDates(
  { from, to }: Span,
  { count, unit }: Quantity,
): Decimal {
  if (count.isZero()) throw new Rejection("SPP_DATE_AMOUNT");
  const packedMonths = (value: Day) =>
    (value.year * 12 + value.month) * 32 + value.day;
  let units =
    unit === "days"
      ? epoch(to) - epoch(from)
      : Math.trunc((packedMonths(to) - packedMonths(from)) / 32);
  if (unit === "years") units = Math.trunc(units / 12);
  return decimal(String(BigInt(units) / BigInt(count.toFixed())));
}

export function compareDates(
  left: string | null,
  right: string | null,
): number {
  return epoch(required(left)) - epoch(required(right));
}

export function dateBetween(
  value: string | null,
  first: string | null,
  last: string | null,
) {
  return compareDates(value, first) >= 0 && compareDates(value, last) <= 0;
}

const unixEpoch = yearStartDay(1970);
const dateYear = (value: string | null) => decimal(required(value).year);
const dateMonth = (value: string | null) => decimal(required(value).month);
const dateDay = (value: string | null) => decimal(required(value).day);

export const dateFact = {
  year: dateYear,
  month: dateMonth,
  day: dateDay,
  dayOfWeek(value: string | null) {
    const weekday = (epoch(required(value)) - unixEpoch + 3) % 7;
    return decimal(((weekday + 7) % 7) + 1);
  },
  dayOfYear(value: string | null) {
    const date = required(value);
    return decimal(epoch(date) - yearStartDay(date.year) + 1);
  },
  isLeapYear(value: string | null) {
    return leap(required(value).year);
  },
  daysInMonth(value: string | null) {
    const { year, month } = required(value);
    return decimal(monthLength(year, month));
  },
  monthStart(value: string | null) {
    return iso({ ...required(value), day: 1 });
  },
  monthEnd(value: string | null) {
    const { year, month } = required(value);
    return iso({ year, month, day: monthLength(year, month) });
  },
  yearStart(value: string | null) {
    return iso({ year: required(value).year, month: 1, day: 1 });
  },
  yearEnd(value: string | null) {
    return iso({ year: required(value).year, month: 12, day: 31 });
  },
};

// Date(text): an ISO date yyyy-MM-dd that exists.
export function dateOf(value: string | null): string {
  if (value === null) throw new Rejection("SPP_DATE_NULL");
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) throw new Rejection("SPP_DATE_INVALID");
  try {
    return iso(parse(value));
  } catch {
    throw new Rejection("SPP_DATE_INVALID");
  }
}

function realDay(year: Decimal | null, month: Decimal | null, day: Decimal | null) {
  if (year === null || month === null || day === null) return null;
  if (!year.isInteger() || !month.isInteger() || !day.isInteger()) return null;
  const [y, m, d] = [year.toNumber(), month.toNumber(), day.toNumber()];
  if (y < 0 || y > 9999 || m < 1 || m > 12 || d < 1 || d > monthLength(y, m))
    return null;
  return { year: y, month: m, day: d };
}

// Date(y, m, d): rejects a day that does not exist.
export function dateFrom(year: Decimal | null, month: Decimal | null, day: Decimal | null): string {
  if (year === null || month === null || day === null) throw new Rejection("SPP_DATE_NULL");
  const found = realDay(year, month, day);
  if (found === null) throw new Rejection("SPP_DATE_INVALID");
  return iso(found);
}

// isDate(y, m, d): true when y-m-d is a real calendar day.
export function isDate(year: Decimal | null, month: Decimal | null, day: Decimal | null) {
  return realDay(year, month, day) !== null;
}
