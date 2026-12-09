import { execFile } from "node:child_process";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { sql } from "kysely";
import { expect } from "vitest";
import { bankCase } from "./bank-test";

const spawn = promisify(execFile);
const probe = fileURLToPath(
  new URL("../.restart/test/restart-probe.js", import.meta.url),
);

for (const [name, start] of [
  ["independentJvmsPreserveDepositReversalAndLedger", "setup"],
  ["abruptExitAfterConfirmedCommitPreservesDepositForReversal", "setupCrash"],
] as const) {
  bankCase(
    name,
    async (bank) => {
      const folder = await mkdtemp(join(tmpdir(), "spp-bank-restart-"));
      try {
        const response = await sql<{
          schema: string;
        }>`SELECT current_schema() AS schema`.execute(bank.test.db);
        const schema = response.rows[0].schema;
        const command = (stage: string) =>
          spawn(
            process.execPath,
            [probe, schema, join(folder, "state.json"), stage],
            {
              timeout: 10_000,
            },
          );
        if (start === "setupCrash")
          await expect(command(start)).rejects.toMatchObject({ code: 73 });
        else await command(start);
        await command("reverse");
        await command("verify");

        const ledger = await sql<{
          count: string;
        }>`SELECT count(*) FROM "SPP_TRANSFER_JOURNAL"`.execute(bank.test.db);
        expect(Number(ledger.rows[0].count)).toBeGreaterThan(0);
      } finally {
        await rm(folder, { recursive: true, force: true });
      }
    },
    30_000,
  );
}
