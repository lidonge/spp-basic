import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";
import test from "node:test";

// A table keyed by a reference (BASKETS primarykey(Basket.member)) reads at /baskets/{memberMemberNo}: the path
// value reaches basket.member.memberNo on both targets, and the read takes no body.

async function startSpring(t, fixture) {
  const child = spawn(
    "java",
    ["-jar", path.resolve(fixture, "spring.jar"), "--server.port=0", "--server.address=127.0.0.1"],
    { stdio: ["ignore", "pipe", "pipe"], timeout: 120_000 },
  );
  const exited = new Promise((resolve) => child.once("close", resolve));
  t.after(async () => {
    child.kill();
    await exited;
  });
  const port = await new Promise((resolve, reject) => {
    let log = "";
    child.once("error", reject);
    child.once("close", (code, signal) =>
      reject(new Error("Spring exited before startup (" + (signal ?? code) + ")\n" + log)));
    child.stderr.setEncoding("utf8").on("data", (chunk) => { log += chunk; });
    child.stdout.setEncoding("utf8").on("data", (chunk) => {
      log += chunk;
      const match = /Tomcat started on port (\d+)/.exec(log);
      if (match) resolve(match[1]);
    });
  });
  return "http://127.0.0.1:" + port;
}

async function startNest(t, fixture) {
  const project = path.resolve(fixture, "ts");
  const schema = `route_${fixture}_${process.pid}`;
  const require = createRequire(path.join(project, "package.json"));
  const { Client } = require("pg");
  const client = new Client({ connectionString: process.env.DATABASE_URL });
  await client.connect();
  let created = false;
  t.after(async () => {
    try {
      if (created) await client.query(`DROP SCHEMA "${schema}" CASCADE`);
    } finally {
      await client.end();
    }
  });
  await client.query(`CREATE SCHEMA "${schema}"`);
  created = true;
  await client.query(`SET search_path TO "${schema}"`);
  await client.query(readFileSync(path.join(project, "schema.sql"), "utf8"));
  const { createApp, databaseUrl, openDatabase } = require("./dist/bootstrap.js");
  const db = openDatabase(databaseUrl(), schema);
  t.after(() => db.destroy());
  const app = await createApp(db);
  t.after(() => app.close());
  await app.listen(0, "127.0.0.1");
  return await app.getUrl();
}

async function call(base, method, route, body) {
  const response = await fetch(base + route, {
    method,
    headers: body === undefined ? {} : { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(10_000),
  });
  const text = await response.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* not JSON */ }
  return { status: response.status, body: json, text };
}

async function exercise(base) {
  const seen = {};
  const ok = async (label, method, route, body, status = 200) => {
    const result = await call(base, method, route, body);
    assert.equal(result.status, status, label + " " + method + " " + route + " -> " + result.status + " " + result.text);
    seen[label] = result.body;
    return result.body;
  };
  await ok("member", "POST", "/members", { member: { memberNo: "M-1", name: "Ann" }, rename: { note: "" } }, 201);
  await ok("basket", "POST", "/baskets", { basket: { member: { memberNo: "M-1" } }, rename: { note: "first" } }, 201);
  // T-1: the read is GET with the key in the path and no body or query.
  const read = await ok("read", "GET", "/baskets/M-1");
  assert.equal(read.basket.member.memberNo, "M-1");
  assert.equal(read.basket.note, "first");
  seen.post = (await call(base, "POST", "/baskets/M-1", {})).status;
  // A write keyed through the reference: the path value is the basket's member number.
  await ok("rename", "POST", "/baskets/M-1/rename", { rename: { note: "second" } });
  assert.equal((await ok("reread", "GET", "/baskets/M-1")).basket.note, "second");
  // The reference stays in the body when the scenario reads more of it; the path still supplies the key.
  const preview = await ok("preview", "POST", "/baskets/M-1/show-basket", { basket: { member: { name: "Zed" } } });
  assert.equal(preview.basket.member.memberNo, "M-1");
  // A numeric key reached through a reference is decoded from the path.
  await ok("store", "POST", "/stores", { store: { storeNo: 7, city: "Oslo" }, rename: { note: "" } }, 201);
  await ok("locker", "POST", "/lockers", { locker: { store: { storeNo: 7 } }, labeling: { label: "L7" } }, 201);
  const locker = await ok("lockerRead", "GET", "/lockers/7");
  assert.equal(String(locker.locker.store.storeNo), "7");
  assert.equal(locker.locker.label, "L7");
  return seen;
}

test("a key reached through a reference binds its path variable in NestJS and Spring", async (t) => {
  const springUrl = await startSpring(t, "keys");
  const nestUrl = await startNest(t, "keys");
  const spring = await exercise(springUrl);
  const nest = await exercise(nestUrl);
  // No POST route at the read path: Spring answers 405 (GET exists there), Nest 404.
  assert.equal(spring.post, 405);
  assert.equal(nest.post, 404);
  for (const label of ["read", "reread", "preview", "lockerRead"])
    assert.deepEqual(nest[label], spring[label], label);
});

test("Petstore reads the registered buyer's cart using only the member number in the path", async (t) => {
  for (const base of [await startSpring(t, "petstore"), await startNest(t, "petstore")]) {
    const buyer = { membershipNumber: "M-1", name: "Ann", email: "ann@example.test", address: "Main Street", tier: "NORMAL" };
    const registered = await call(base, "POST", "/buyers", { buyer });
    assert.equal(registered.status, 201, registered.text);
    const read = await call(base, "GET", "/carts/M-1");
    assert.equal(read.status, 200, read.text);
    assert.equal(read.body.cart.buyer.membershipNumber, buyer.membershipNumber);
    assert.deepEqual(read.body.cart.lines, []);
  }
});
