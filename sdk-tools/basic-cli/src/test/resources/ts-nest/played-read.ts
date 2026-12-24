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
          expect(response.status).not.toBe(400);
          const body = await response.json();
          expect(JSON.stringify(body)).not.toContain("INVALID_REQUEST");
          expect(body).not.toHaveProperty("code");
          expect(body).not.toHaveProperty("error");
          expect(body).not.toHaveProperty("payer");
          expect(body).not.toHaveProperty("participants");
        }

        // Nest sends a generic HTTP 500. The service failure carries the conversion details.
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
