import { expect, test } from "vitest";
import { databaseCase } from "./test/database-case";

// Status of a business rejection the APP does not map, on the derived route (POST /rows) and on the APP route
// (POST /limits/place). FALLBACK is 0 for no domain fallback, else the fallback the fixture declares (the test copy
// replaces it). ACCOUNT_FROZEN is declared 403 in both fixtures.
const FALLBACK = 0;

async function post(address: string, path: string, body: string) {
  const reply = await fetch(address + path, { method: "POST", headers: { "content-type": "application/json" }, body });
  return { status: reply.status, type: reply.headers.get("content-type") ?? "", text: await reply.text() };
}

// the fallback, else the name rules (the TypeScript filter has them on every REST route), else 400
const expected = (mode: string, nameRule: number) => (mode === "frozen" ? 403 : FALLBACK !== 0 ? FALLBACK : nameRule);
const modes: Array<[string, number]> = [["limit", 400], ["frozen", 0], ["missing", 404], ["dup", 409], ["invalid", 400]];

async function cells(address: string, route: string, wanted: Array<[string, number]>) {
  let serial = 0;
  for (const [mode, nameRule] of wanted) {
    const code = "c" + serial++;
    const reply = route === "derived"
      ? await post(address, "/rows", JSON.stringify({ row: { code, mode } }))
      : await post(address, "/limits/place", JSON.stringify({ code, mode }));
    console.log(`MATRIX|ts|${route}|${mode}|${reply.status}|${reply.text}`);
    const want = expected(mode, nameRule);
    expect(reply.status, `${route} ${mode} ${reply.text}`).toBe(want);
    expect(reply.type).toContain("application/problem+json");
    expect(JSON.parse(reply.text)).toMatchObject({ status: want, title: "Business rejection" });
  }
}

// the code that matches no name rule: the fallback, else 400 (422 on the base)
test("an unmapped rejection on the derived route answers 400", async () => {
  await databaseCase(async (t) => cells(t.address, "derived", [["limit", 400], ["hold", 400]]), false, "limits");
});

test("an unmapped rejection on the APP route answers 400", async () => {
  await databaseCase(async (t) => cells(t.address, "declared", [["limit", 400], ["hold", 400]]), false, "limits");
});

// declared status, name rules and fallback are not touched by the default
test("the declared status and the name rules stay on both routes", async () => {
  await databaseCase(
    async (t) => {
      const rest: Array<[string, number]> = [["frozen", 0], ["missing", 404], ["dup", 409], ["invalid", 400]];
      await cells(t.address, "derived", rest);
      await cells(t.address, "declared", rest);
    },
    false,
    "limits",
  );
});

test("an unreadable body is malformed and the envelope route answers 400 with the code", async () => {
  await databaseCase(
    async (t) => {
      for (const path of ["/rows", "/limits/place", "/api/limits.open"]) {
        const reply = await post(t.address, path, '{"mode":');
        console.log(`MATRIX|ts|${path}|bad-json|${reply.status}|${reply.text}`);
        expect(reply.status, `${path} ${reply.text}`).toBe(400);
        expect(JSON.parse(reply.text)[path.startsWith("/api/") ? "error" : "code"]).toBe("MALFORMED_REQUEST");
      }
      const envelope = await post(t.address, "/api/limits.open", JSON.stringify({ row: { code: "e1", mode: "limit" } }));
      console.log(`MATRIX|ts|envelope|limit|${envelope.status}|${envelope.text}`);
      expect(envelope.status, envelope.text).toBe(400);
      expect(JSON.parse(envelope.text).error).toBe("LIMIT_EXCEEDED");
    },
    false,
    "limits",
  );
});

test("a failure that is not a business rejection is a 500", async () => {
  await databaseCase(
    async (t) => {
      const reply = await post(t.address, "/rows", JSON.stringify({ row: { code: "a\u0000b", mode: "plain" } }));
      console.log(`MATRIX|ts|derived|nul-key|${reply.status}|${reply.text}`);
      expect(reply.status, reply.text).toBe(500);
      expect(JSON.parse(reply.text)).toEqual({ error: "INTERNAL_ERROR" });
    },
    false,
    "limits",
  );
});
