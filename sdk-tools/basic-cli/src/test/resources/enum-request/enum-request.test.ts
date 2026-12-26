import { expect, test } from "vitest";
import { databaseCase } from "./test/database-case";

// A request body the server cannot decode (unknown enum code, bad JSON) is a 400 on the envelope and the REST route.
test("an unknown enum code and bad json are client errors on both routes", async () => {
  await databaseCase(
    async (t) => {
      const routes = [["envelope", "/api/kinds.plain"], ["rest", "/kinds/classify"]];
      const inputs = [
        ["unknown-enum", '{"item":{"kind":"NOPE"},"kind":"NOPE"}'],
        ["bad-json", '{"kind":'],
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
