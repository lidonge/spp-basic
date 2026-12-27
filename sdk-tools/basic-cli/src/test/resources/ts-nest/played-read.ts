import { expect, test } from "vitest";
import { readPocket } from "../src/domains/a/model";
import { insertPocket } from "../src/domains/a/repository";
import { readAsk, readPayer } from "../src/domains/b/model";
import { Service } from "../src/domains/b/service";
import { Rejection } from "../src/problem";
import { databaseCase } from "./database-case";

export function playedReadFails(
  name: string,
  providerFacts: Record<string, unknown>,
  diagnostics: RegExp[],
) {
  test(name, async () => {
    await databaseCase(
      async ({ address, db }) => {
        const account = "P";
        await insertPocket(db, readPocket({ account, ...providerFacts }));
        const ask = { account };
        const responses = await Promise.all(
          ["/api/b.showPayer", "/b/show-payer"].map((route) =>
            fetch(address + route, {
              method: "POST",
              headers: { "content-type": "application/json" },
              body: JSON.stringify({ ask }),
            }),
          ),
        );
        expect(responses.map((response) => response.status)).toEqual([500, 500]);
        for (const response of responses) {
          expect(response.headers.has("retry-after")).toBe(false);
          expect(await response.json()).toEqual({ error: "INTERNAL_ERROR" });
        }

        // Conversion details are available to the service caller and stay out of the HTTP response.
        const read = new Service(db).showPayer(readAsk(ask), readPayer({}));
        await expect(read).rejects.toBeInstanceOf(Error);
        await expect(read).rejects.not.toBeInstanceOf(Rejection);
        for (const diagnostic of diagnostics)
          await expect(read).rejects.toThrow(diagnostic);
      },
      false,
      "a",
    );
  });
}
