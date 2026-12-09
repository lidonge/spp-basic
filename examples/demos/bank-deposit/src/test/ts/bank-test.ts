import { readFile } from "node:fs/promises";
import { expect, test } from "vitest";
import { decimal } from "../src/decimal";
import { databaseCase, type TestCase } from "./database-case";
import { bindFixture, defaultParticipants } from "./fixture-defaults";
import { accountInputs, opening, repaymentAccounts } from "./inputs";

export type Facts = Record<string, unknown>;

export function at(value: unknown, path: string): unknown {
  for (const key of path.replace(/\[(\d+)\]/g, ".$1").split(".")) {
    if (value === null || typeof value !== "object") return undefined;
    value = (value as Facts)[key];
  }
  return value;
}

export function equalFact(actual: unknown, expected: unknown) {
  if (typeof expected === "number") {
    expect(actual).not.toBeNull();
    expect(actual).not.toBeUndefined();
    expect(decimal(String(actual)).eq(expected)).toBe(true);
  } else {
    expect(actual).toEqual(expected);
  }
}

export async function vectors<T>(
  filename: string,
  expected: number,
): Promise<T[]> {
  const raw = await readFile(
    new URL("./resources/" + filename, import.meta.url),
    "utf8",
  );
  const cases = JSON.parse(raw) as T[];
  expect(cases).toHaveLength(expected);
  return cases;
}

export class BankTest {
  constructor(readonly test: TestCase) {}

  async call(scene: string, participants: Facts) {
    await this.test.request(
      "bankdeposit." + scene,
      JSON.stringify(defaultParticipants("bankdeposit", scene, participants)),
    );
    this.test.accepted();
    return this.test.reply("") as Facts;
  }

  async reject(scene: string, input: Facts, code: string) {
    await this.test.request(
      "bankdeposit." + scene,
      JSON.stringify(defaultParticipants("bankdeposit", scene, input)),
    );
    this.test.rejected(code);
  }

  prepare(scene: string, input: Facts) {
    return bindFixture(this.test.db, "bankdeposit", scene, input);
  }

  async remote(scene: string, input: Facts, caller: string, serial: string) {
    const context = {
      caller,
      serial,
      origin: "SERVICE" as const,
      replayed: false,
    };
    const reply = await this.prepare(scene, input).execute(context);
    return { reply, replayed: context.replayed };
  }

  async open() {
    await this.call("openBankRepaymentAccounts", repaymentAccounts);
    await this.call("openDepositAccount", opening());
  }

  async balances() {
    return this.call("readDepositAccount", accountInputs());
  }
}

export function bankCase(
  name: string,
  run: (bank: BankTest) => Promise<void>,
  timeout?: number,
) {
  test(
    name,
    async () => databaseCase((t) => run(new BankTest(t)), true, "bankdeposit"),
    timeout,
  );
}
