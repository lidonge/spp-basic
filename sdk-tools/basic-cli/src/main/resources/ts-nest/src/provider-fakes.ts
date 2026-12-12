import { AsyncLocalStorage } from "node:async_hooks";
import { inputDecimal } from "./decimal";
import { confirmIdentity, inputObject, type Input } from "./wire";

type Fixture = { domain: string; outcomes: ReadonlyMap<string, unknown> };
const fixtures = new AsyncLocalStorage<Fixture>();

export function withProviderFakes(
  domain: string,
  outcomes: ReadonlyMap<string, unknown>,
  run: () => void,
) {
  fixtures.run({ domain, outcomes }, run);
}

function reply(domain: string, service: string) {
  const fixture = fixtures.getStore();
  // A provider that the test did not fake runs for real, as in the LOCAL application.
  if (
    fixture?.domain !== domain ||
    fixture.outcomes.size === 0 ||
    !fixture.outcomes.has(service)
  )
    return undefined;
  return inputObject(fixture.outcomes.get(service));
}

interface Argument {
  name: string;
  type: string;
  value: object | object[];
  read: (input: unknown) => object;
}

export function applyProviderFake(
  domain: string,
  service: string,
  query: boolean,
  arguments_: readonly Argument[],
): boolean {
  const result = reply(domain, service);
  if (!result) return false;
  const used = new Set<string>();
  for (const argument of arguments_) {
    if (Array.isArray(argument.value)) {
      const name = Object.hasOwn(result, argument.name)
        ? argument.name
        : "rows";
      const rows = result[name];
      if (rows !== undefined) {
        if (!Array.isArray(rows))
          throw new Error("Expected a fake provider collection");
        argument.value.splice(
          0,
          argument.value.length,
          ...rows.map(argument.read),
        );
        used.add(name);
      }
      if (query)
        for (const member of argument.value) confirmIdentity(member, true);
    } else {
      const fields: Record<string, unknown> = Object.create(null);
      for (const [key, supplied] of Object.entries(result)) {
        if (
          [argument.name, argument.type].some(
            (name) => name.toLowerCase() === key.toLowerCase(),
          )
        ) {
          Object.assign(fields, inputObject(supplied));
          used.add(key);
        } else if (Object.hasOwn(argument.value, key)) {
          fields[key] = supplied;
          used.add(key);
        }
      }
      const decoded = argument.read(fields) as Input;
      for (const key of Object.keys(fields))
        Reflect.set(argument.value, key, decoded[key]);
      if (query) confirmIdentity(argument.value, true);
    }
  }
  if (Object.keys(result).some((key) => !used.has(key)))
    throw new Error("Unexpected fake provider reply facts on " + service);
  return true;
}

export function fakeTransfers(domain: string, service: string) {
  const result = reply(domain, service);
  if (!result) return null;
  const transfers = result.transfers ?? [];
  if (!Array.isArray(transfers))
    throw new Error("Expected fake provider transfers");
  return transfers.map((value) => {
    const { from, to, amount } = inputObject(value);
    if (typeof from !== "string" || typeof to !== "string")
      throw new Error("Expected fake provider transfer paths");
    return { from, to, amount: inputDecimal(amount) };
  });
}
