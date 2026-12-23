import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createRequire } from "node:module";
import path from "node:path";
import test from "node:test";

async function startSpring(t) {
  const child = spawn(
    "java",
    [
      "-jar",
      process.env.SPP_PARITY_SPRING_JAR,
      "--server.port=0",
      "--server.address=127.0.0.1",
    ],
    { stdio: ["ignore", "pipe", "pipe"], timeout: 60_000 },
  );
  const exited = new Promise((resolve) => child.once("close", resolve));
  t.after(async () => {
    child.kill();
    await exited;
  });

  const port = await new Promise((resolve, reject) => {
    let log = "";
    child.once("error", reject);
    child.once("close", (code, signal) => {
      reject(
        new Error(
          "Spring exited before startup (" + (signal ?? code) + ")\n" + log,
        ),
      );
    });
    child.stderr.setEncoding("utf8").on("data", (chunk) => {
      log += chunk;
    });
    child.stdout.setEncoding("utf8").on("data", (chunk) => {
      log += chunk;
      const match = /Tomcat started on port (\d+)/.exec(log);
      if (match) resolve(match[1]);
    });
  });
  return "http://127.0.0.1:" + port;
}

async function preview(baseUrl) {
  // preview is a readonly Scenario with no request facts (3efbbad2), so both targets derive GET /ledger/preview.
  const response = await fetch(baseUrl + "/ledger/preview", {
    method: "GET",
    signal: AbortSignal.timeout(10_000),
  });
  return { status: response.status, body: await response.json() };
}

test("the emitted tutorial returns the same HTTP result in NestJS and Spring", async (t) => {
  const require = createRequire(
    path.join(process.env.SPP_PARITY_NEST_PROJECT, "package.json"),
  );
  const {
    createApp,
    databaseUrl,
    openDatabase,
  } = require("./dist/bootstrap.js");
  const db = openDatabase(databaseUrl());
  t.after(() => db.destroy());
  const app = await createApp(db);
  t.after(() => app.close());
  await app.listen(0, "127.0.0.1");

  const springUrl = await startSpring(t);
  const [spring, nest] = await Promise.all([
    preview(springUrl),
    preview(await app.getUrl()),
  ]);
  assert.deepEqual(nest, spring);
  // Replies nest each participant under its wire name (f8ca822e).
  assert.deepEqual(nest, { status: 200, body: { facts: { amount: 14 } } });
});
