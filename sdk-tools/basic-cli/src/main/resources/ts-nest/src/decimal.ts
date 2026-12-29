import Decimal from "decimal.js";
import { Rejection } from "./problem";

export type { Decimal };

const Decimal128 = Decimal.clone({
  precision: 34,
  rounding: Decimal.ROUND_HALF_EVEN,
});

function arithmeticError(): never {
  throw new Rejection("QUANTUM_AMOUNT_ARITHMETIC");
}

export function decimal(value: string | number | Decimal | null | undefined): Decimal {
  // A numeric with no value (an unset field) is zero.
  if (value === null || value === undefined) return new Decimal(0);
  const result = new Decimal(value);
  if (!result.isFinite()) return arithmeticError();
  return result;
}

export function assignDecimal(
  value: Decimal,
  precision: number,
  scale: number,
  mode: Decimal.Rounding,
): Decimal;
export function assignDecimal(
  value: Decimal | null,
  precision: number,
  scale: number,
  mode: Decimal.Rounding,
): Decimal | null;
export function assignDecimal(
  value: Decimal | null,
  precision: number,
  scale: number,
  mode: Decimal.Rounding,
): Decimal | null {
  if (value === null) return null;
  // The Java RoundingMode ordinal 7 represents UNNECESSARY.
  if (mode === 7 && value.decimalPlaces() > scale) return arithmeticError();
  const rounded = value.toDecimalPlaces(
    scale,
    mode === 7 ? Decimal.ROUND_DOWN : mode,
  );
  if (!rounded.isZero() && rounded.e >= precision - scale)
    return arithmeticError();
  return rounded;
}

export function integer(value: Decimal, bits: 32 | 64): Decimal {
  const limit = bits === 32 ? "2147483648" : "9223372036854775808";
  if (!value.isInteger() || value.lt("-" + limit) || value.gte(limit))
    return arithmeticError();
  return value;
}

const digits = (value: Decimal) => value.sd();
const leastPlace = (value: Decimal) => value.e - digits(value) + 1;

export function add(left: Decimal, right: Decimal): Decimal {
  const precision =
    Math.max(left.e, right.e) -
    Math.min(leastPlace(left), leastPlace(right)) +
    2;
  const Exact = Decimal.clone({ precision });
  return new Exact(left).plus(right);
}

export function subtract(left: Decimal, right: Decimal): Decimal {
  return add(left, right.negated());
}

export function multiply(left: Decimal, right: Decimal): Decimal {
  const Exact = Decimal.clone({ precision: digits(left) + digits(right) });
  return new Exact(left).times(right);
}

export function divide(left: Decimal, right: Decimal): Decimal {
  if (right.isZero()) return arithmeticError();
  // Only the reduced denominator's prime factors determine whether the decimal terminates.
  const coefficient = (value: Decimal) =>
    BigInt(value.abs().toExponential().split("e")[0].replace(".", ""));
  let numerator = coefficient(left);
  let denominator = coefficient(right);
  while (denominator !== 0n) {
    [numerator, denominator] = [denominator, numerator % denominator];
  }
  denominator = coefficient(right) / numerator;
  let powersOfTwo = 0;
  let powersOfFive = 0;
  while (denominator % 2n === 0n) {
    denominator /= 2n;
    powersOfTwo++;
  }
  while (denominator % 5n === 0n) {
    denominator /= 5n;
    powersOfFive++;
  }
  const Quotient =
    denominator === 1n
      ? Decimal.clone({
          precision: digits(left) + Math.max(powersOfTwo, powersOfFive),
        })
      : Decimal128;
  return new Quotient(left).div(right);
}

export function inputDecimal(value: unknown): Decimal | null {
  return decode(value, parseDecimal);
}

export function inputInteger(value: unknown, bits: 32 | 64): Decimal | null {
  return decode(value, (input) => integer(parseDecimal(input), bits));
}

function parseDecimal(input: unknown): Decimal {
  if (typeof input !== "number" && typeof input !== "string")
    throw new Rejection("INVALID_REQUEST");
  if (
    !/^[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?$/.test(
      String(input),
    )
  )
    throw new Rejection("INVALID_REQUEST");
  return decimal(input);
}

export function inputString(value: unknown): string | null {
  return decode(value, (input) => {
    if (typeof input !== "string") throw new Error();
    return input;
  });
}

export function inputBoolean(value: unknown): boolean | null {
  return decode(value, (input) => {
    if (typeof input !== "boolean") throw new Error();
    return input;
  });
}

function decode<T>(value: unknown, convert: (input: unknown) => T): T | null {
  if (value == null) return null;
  try {
    return convert(value);
  } catch {
    throw new Rejection("INVALID_REQUEST");
  }
}

export function decimalEquals(
  left: Decimal | null,
  right: Decimal | null,
): boolean {
  if (left === null || right === null) return left === right;
  return left.eq(right);
}

export { Decimal as DecimalValue };

export function remainder(left: Decimal, right: Decimal): Decimal {
  if (right.isZero()) return arithmeticError();
  const Exact = Decimal.clone({
    precision: Math.max(digits(left), digits(right)),
  });
  return new Exact(left).mod(right);
}

export function power(base: Decimal, exponent: Decimal): Decimal {
  if (base.isZero() && exponent.isNegative()) return arithmeticError();
  if (!exponent.isInteger()) {
    if (base.isNegative()) return arithmeticError();
    return decimal(new Decimal128(base).pow(exponent));
  }
  if (exponent.isNegative()) return decimal(new Decimal128(base).pow(exponent));
  let remaining = BigInt(exponent.toFixed());
  let factor = base;
  let result = decimal(1);
  while (remaining > 0n) {
    if (remaining % 2n !== 0n) result = multiply(result, factor);
    remaining /= 2n;
    if (remaining > 0n) factor = multiply(factor, factor);
  }
  return result;
}

export function root(base: Decimal, degree: Decimal): Decimal {
  if (
    !degree.isInteger() ||
    degree.lte(0) ||
    (base.isNegative() && !degree.eq(1))
  )
    return arithmeticError();
  if (degree.eq(1)) return base;
  if (degree.eq(2)) return decimal(new Decimal128(base).sqrt());
  const Work = Decimal.clone({
    precision: 70,
    rounding: Decimal.ROUND_HALF_EVEN,
  });
  return decimal(
    new Work(base).pow(new Work(1).div(degree)).toSignificantDigits(34),
  );
}

export function logarithm(value: Decimal): Decimal {
  if (value.lte(0)) return arithmeticError();
  return decimal(new Decimal128(value).ln());
}

export function clamp(
  value: Decimal,
  minimum: Decimal,
  maximum: Decimal,
): Decimal {
  if (minimum.gt(maximum)) return arithmeticError();
  return Decimal.max(minimum, Decimal.min(value, maximum));
}

export function round(
  value: Decimal,
  scale: number,
  mode: Decimal.Rounding,
): Decimal {
  if (scale >= 0) return value.toDecimalPlaces(scale, mode);
  const factor = decimal("1e" + -scale);
  return multiply(divide(value, factor).toDecimalPlaces(0, mode), factor);
}

export function divideRounded(
  left: Decimal,
  right: Decimal,
  scale: number,
  mode: Decimal.Rounding,
): Decimal {
  if (right.isZero()) return arithmeticError();
  const coefficient = (value: Decimal) =>
    BigInt(value.abs().toExponential().split("e")[0].replace(".", ""));
  let numerator = coefficient(left);
  let denominator = coefficient(right);
  const shift = leastPlace(left) - leastPlace(right) + scale;
  if (shift > 0) numerator *= 10n ** BigInt(shift);
  else if (shift < 0) denominator *= 10n ** BigInt(-shift);
  const quotient = numerator / denominator;
  const rest = numerator % denominator;
  const negative = left.isNegative() !== right.isNegative();
  const increment =
    rest !== 0n &&
    (mode === Decimal.ROUND_UP ||
      (mode === Decimal.ROUND_CEIL && !negative) ||
      (mode === Decimal.ROUND_FLOOR && negative) ||
      (mode === Decimal.ROUND_HALF_UP && rest * 2n >= denominator) ||
      (mode === Decimal.ROUND_HALF_DOWN && rest * 2n > denominator) ||
      (mode === Decimal.ROUND_HALF_EVEN &&
        (rest * 2n > denominator ||
          (rest * 2n === denominator && quotient % 2n === 1n))));
  return decimal(
    (negative ? "-" : "") + (quotient + (increment ? 1n : 0n)) + "e" + -scale,
  );
}
