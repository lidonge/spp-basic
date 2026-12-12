import { add, decimal, DecimalValue, type Decimal } from "./decimal";
import { Rejection } from "./problem";

type Items<T> = readonly T[] | null | undefined;
type Test<T> = ((item: T) => boolean | null) | null;

/** Array chains a[cond].field.terminal: each is one plain loop, with no intermediate array. A null predicate matches every element. */
export const collect = {
  filter<T>(items: Items<T>, test: Test<T>): T[] {
    const result: T[] = [];
    if (!items) return result;
    for (let i = 0; i < items.length; i++) if (test === null || test(items[i])) result.push(items[i]);
    return result;
  },
  project<T, R>(items: Items<T>, test: Test<T>, field: (item: T) => R): R[] {
    const result: R[] = [];
    if (!items) return result;
    for (let i = 0; i < items.length; i++) if (test === null || test(items[i])) result.push(field(items[i]));
    return result;
  },
  first<T>(items: Items<T>, test: Test<T>): T | null {
    if (!items) return null;
    for (let i = 0; i < items.length; i++) if (test === null || test(items[i])) return items[i];
    return null;
  },
  last<T>(items: Items<T>, test: Test<T>): T | null {
    if (!items) return null;
    for (let i = items.length - 1; i >= 0; i--) if (test === null || test(items[i])) return items[i];
    return null;
  },
  /** a[i]: the element at position i (from 0); a position outside the array is rejected with SPP_ARRAY_RANGE. */
  at<T>(items: Items<T>, index: Decimal | null): T {
    if (index === null || !index.isInteger() || index.lt(0) || !items || index.gte(items.length))
      throw new Rejection("SPP_ARRAY_RANGE");
    return items[index.toNumber()];
  },
  atOf<T, R>(items: Items<T>, index: Decimal | null, field: (item: T) => R): R | null {
    const item = collect.at(items, index);
    return item === null || item === undefined ? null : field(item);
  },
  firstOf<T, R>(items: Items<T>, test: Test<T>, field: (item: T) => R): R | null {
    const item = collect.first(items, test);
    return item === null ? null : field(item);
  },
  lastOf<T, R>(items: Items<T>, test: Test<T>, field: (item: T) => R): R | null {
    const item = collect.last(items, test);
    return item === null ? null : field(item);
  },
  exists<T>(items: Items<T>, test: Test<T>): boolean {
    if (!items) return false;
    for (let i = 0; i < items.length; i++) if (test === null || test(items[i])) return true;
    return false;
  },
  count<T>(items: Items<T>, test: Test<T>): number {
    let count = 0;
    if (!items) return count;
    for (let i = 0; i < items.length; i++) if (test === null || test(items[i])) count++;
    return count;
  },
  /** Exact decimal sum; 0 when nothing matches. */
  sum<T>(items: Items<T>, test: Test<T>, field: (item: T) => Decimal | null): Decimal {
    let total = decimal(0);
    if (!items) return total;
    for (let i = 0; i < items.length; i++) {
      if (test !== null && !test(items[i])) continue;
      const value = field(items[i]);
      if (value !== null) total = add(total, value);
    }
    return total;
  },
  /** Smallest value, or null when nothing matches. */
  min<T>(items: Items<T>, test: Test<T>, field: (item: T) => Decimal | null): Decimal | null {
    let best: Decimal | null = null;
    if (!items) return best;
    for (let i = 0; i < items.length; i++) {
      if (test !== null && !test(items[i])) continue;
      const value = field(items[i]);
      if (value !== null && (best === null || value.cmp(best) < 0)) best = value;
    }
    return best;
  },
  /** Largest value, or null when nothing matches. */
  max<T>(items: Items<T>, test: Test<T>, field: (item: T) => Decimal | null): Decimal | null {
    let best: Decimal | null = null;
    if (!items) return best;
    for (let i = 0; i < items.length; i++) {
      if (test !== null && !test(items[i])) continue;
      const value = field(items[i]);
      if (value !== null && (best === null || value.cmp(best) > 0)) best = value;
    }
    return best;
  },
};

void DecimalValue;
