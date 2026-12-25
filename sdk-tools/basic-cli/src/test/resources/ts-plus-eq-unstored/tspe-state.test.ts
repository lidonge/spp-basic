import { expect, test } from "vitest";
import { sql } from "kysely";
import { databaseCase } from "./database-case";

// A refused += or -= leaves no member row and no link row, and answers 400 with the code on the default route.
async function count(t: { db: any }, table: string) {
  const result = await sql<{ n: string }>`SELECT COUNT(*) AS n FROM ${sql.raw(table)}`.execute(t.db);
  return Number(result.rows[0].n);
}

async function post(address: string, route: string, body: unknown) {
  const reply = await fetch(address + "/api/" + route, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });
  return { status: reply.status, body: JSON.parse(await reply.text()) as Record<string, unknown> };
}

const vault = { code: "V", free: 10 };
async function seedVault(t: { request: (route: string, body: string) => Promise<void> }) {
  await t.request("tspe.seed", JSON.stringify({ account: { code: "Z" }, vault, request: { code: "Z", vault: "V" } }));
}

test("a refused += answers 400 with the code and leaves no member or link row", async () => {
  await databaseCase(async (t) => {
    await seedVault(t);
    const holds = await count(t, '"SPP_HOLD"'), links = await count(t, "spp_accounts_holds");
    const reply = await post(t.address, "tspe.addToUnstored", { account: { code: "U" }, request: { code: "U", vault: "V", eventNo: "E1", amount: 1 } });
    expect(reply.status, JSON.stringify(reply.body)).toBe(400);
    expect(reply.body.error).toBe("STORED_COLLECTION_OWNER_REQUIRED");
    expect(await count(t, '"SPP_HOLD"')).toBe(holds);
    expect(await count(t, "spp_accounts_holds")).toBe(links);
  }, true, "tspe");
});

test("a refused -= answers 400 with the code", async () => {
  await databaseCase(async (t) => {
    const reply = await post(t.address, "tspe.removeFromUnstored", { account: { code: "U" }, request: { code: "U", eventNo: "E1", amount: 1 } });
    expect(reply.status, JSON.stringify(reply.body)).toBe(400);
    expect(reply.body.error).toBe("STORED_COLLECTION_OWNER_REQUIRED");
  }, true, "tspe");
});

test("a rolled-back insert with members leaves no owner, member or link row, and the second transaction is refused", async () => {
  await databaseCase(async (t) => {
    await seedVault(t);
    const owners = await count(t, '"ACCOUNTS"'), holds = await count(t, '"SPP_HOLD"'), links = await count(t, "spp_accounts_holds");
    const reply = await post(t.address, "tspe.failThenAdd", { account: { code: "G", holds: [{ eventNo: "E0" }] }, request: { code: "G", vault: "V", eventNo: "E1", amount: 1 } });
    expect(reply.status, JSON.stringify(reply.body)).toBe(400);
    expect(reply.body.error).toBe("STORED_COLLECTION_OWNER_REQUIRED");
    expect(await count(t, '"ACCOUNTS"')).toBe(owners);
    expect(await count(t, '"SPP_HOLD"')).toBe(holds);
    expect(await count(t, "spp_accounts_holds")).toBe(links);
  }, true, "tspe");
});
