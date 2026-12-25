import { randomFillSync } from "node:crypto";

/**
 * RFC 9562 UUIDv7 text for number(): 48-bit milliseconds, version 7, a 12-bit counter, variant 10 and 62 random
 * bits. The stamp is `milliseconds << 12 | counter`; it increases inside this process, a burst past 4096 in one
 * millisecond carries into the time and a clock that steps back keeps counting.
 */
export function formatUuid7(stamp: bigint, random: Uint8Array): string {
  const bytes = new Uint8Array(16);
  const time = stamp >> 12n;
  const counter = Number(stamp & 0xfffn);
  for (let i = 0; i < 6; i++) bytes[i] = Number((time >> BigInt(8 * (5 - i))) & 0xffn);
  bytes[6] = 0x70 | (counter >> 8);
  bytes[7] = counter & 0xff;
  bytes.set(random.subarray(0, 8), 8);
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

export function createUuid7(
  clock: () => number = Date.now,
  random: (bytes: Uint8Array) => void = (bytes) => { randomFillSync(bytes); },
): () => string {
  let last = 0n;
  return () => {
    const now = BigInt(clock()) << 12n;
    last = now > last ? now : last + 1n;
    const bytes = new Uint8Array(8);
    random(bytes);
    return formatUuid7(last, bytes);
  };
}

export const uuid7 = createUuid7();
