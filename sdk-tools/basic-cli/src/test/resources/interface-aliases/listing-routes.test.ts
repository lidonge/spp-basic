import { expect, test } from "vitest";
import { databaseCase } from "./test/database-case";

// A-571: both interface blocks of one scenario answer with their own projection; a collection scenario takes a route.
test("each interface block of a scenario is its own route", async () => {
  await databaseCase(
    async (t) => {
      const primary = await fetch(t.address + "/listing/entries/g1?code=c1", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ entry: { details: "d", order: 2 } }),
      });
      expect(primary.status).toBe(200);
      const first = await primary.json();
      expect(first.reference).toBe("g1");
      expect(first.record.code).toBe("c1");
      expect(Number(first.sequence)).toBe(3);
      expect(first.Group).toBeUndefined();

      const alias = await fetch(t.address + "/listing/Groups/g2/Entries/e2/Preview", {
        method: "PUT",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ Order: 4 }),
      });
      expect(alias.status).toBe(200);
      const second = await alias.json();
      expect(second.Group.Reference).toBe("g2");
      expect(second.Group.Entry).toBe("e2");
      expect(Number(second.NextOrder)).toBe(5);
      expect(second.reference).toBeUndefined();

      const omitted = await fetch(t.address + "/listing/entries/g1?code=c1", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ entry: { details: null, order: 2 } }),
      });
      expect(omitted.status).toBe(200);
      expect(await omitted.text()).toBe('{"record":{"code":"c1"},"reference":"g1","sequence":3}');

      const range = await fetch(t.address + "/listing/ranges/x?from=B&at=1");
      expect(range.status).toBe(200);
      expect(Array.isArray((await range.json()).results)).toBe(true);
    },
    false,
    "listing",
  );
});
