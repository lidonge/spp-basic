import { expect, test } from "vitest";
import { sql } from "kysely";
import { databaseCase } from "./test/database-case";

// A request body the server cannot decode (unknown enum code, bad JSON) is a 400 on the envelope and the REST route.
test("an unknown enum code and bad json are client errors on both routes", async () => {
  await databaseCase(
    async (t) => {
      const routes = [["envelope", "/api/kinds.plain"], ["rest", "/kinds/classify"]];
      const inputs = [
        ["unknown-enum", '{"item":{"kind":"NOPE"},"kind":"NOPE"}'],
        ["bad-json", '{"kind":'],
        ["wrong-type", '{"item":{"count":"bad"},"count":"bad"}'],
        ["wrong-array", '{"item":{"lines":{}},"lines":{}}'],
      ];
      for (const [route, path] of routes) {
        for (const [input, body] of inputs) {
          const reply = await fetch(t.address + path, {
            method: "POST",
            headers: { "content-type": "application/json" },
            body,
          });
          const text = await reply.text();
          console.log(`MATRIX|ts|${route}|${input}|${reply.status}|${text}`);
          expect(reply.status, `${route} ${input} ${text}`).toBe(400);
          expect(JSON.parse(text)[route === "rest" ? "code" : "error"]).toBe("MALFORMED_REQUEST");
          if (route === "rest" && input === "bad-json") {
            expect(reply.headers.get("content-type")).toContain("application/problem+json");
            expect(JSON.parse(text)).toEqual({
              type: "about:blank", title: "Business rejection", status: 400,
              detail: "MALFORMED_REQUEST", instance: path, code: "MALFORMED_REQUEST",
            });
          }
        }
      }
    },
    false,
    "kinds",
  );
});

test("a null participant is malformed on both routes", async () => {
  await databaseCase(async (t) => {
    const lines = [{n: 1}, null];
    for (const path of ["/api/kinds.inspect", "/api/kinds.plain", "/kinds/classify"]) {
      const reply = await fetch(t.address + path, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(path.endsWith("plain") ? {item: {lines}} : {lines}),
      });
      const error = await reply.json();
      expect(reply.status, path + " " + JSON.stringify(error)).toBe(400);
      expect(path.startsWith("/api/") ? error.error : error.code).toBe("MALFORMED_REQUEST");
    }
    const valid = await fetch(t.address + "/api/kinds.inspect", {
      method: "POST", headers: { "content-type": "application/json" }, body: '{"lines":[{}]}',
    });
    expect(valid.status).toBe(200);
  }, false, "kinds");
});

test("business status mapping and stored data are independent of request decoding", async () => {
  await databaseCase(async (t) => {
    const post = (path: string, body: unknown) => fetch(t.address + path, {
      method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body),
    });
    const business = await post("/kinds/classify", { count: 42 });
    expect(business.status).toBe(409);
    expect(await business.json()).toMatchObject({ code: "MALFORMED_REQUEST" });

    const key = { item: { code: "legacy" } };
    expect((await post("/api/kinds.addItem", key)).status).toBe(200);
    await sql`UPDATE "ITEMS" SET "LINES" = '[{"n":7},null]' WHERE "CODE" = 'legacy'`.execute(t.db);
    const read = await post("/api/kinds.readItem", key);
    expect(read.status).toBe(200);
    expect((await read.json()).participants.item.lines[0].n).toBe(7);
  }, false, "kinds");
});
