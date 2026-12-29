// One dedicated writer owns the log descriptor, its offsets and the independent PostgreSQL connection.
// File operations are synchronous on this thread. Incoming calls can append while a batch awaits commit.
const fs = require("node:fs");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const { parentPort: port, workerData: config } = require("node:worker_threads");
const { Kysely, PostgresDialect } = require("kysely");
const { Pool } = require("pg");

const { name, directory, fsync, table, connectionString, schema } = config;
const batchSize = Number(process.env["spp.async.batchSize"] ?? 64);
const batchMillis = batchSize === 1 ? 0 : Number(process.env["spp.async.batchMillis"] ?? 10);
if (!Number.isSafeInteger(batchSize) || batchSize < 1 ||
    !Number.isSafeInteger(batchMillis) || batchMillis < 0 || batchMillis > 2147483647)
  throw new Error("Invalid durable insert batch settings");

const pool = new Pool({ connectionString, max: 1, options: schema ? "-c search_path=" + schema : undefined });
pool.on("error", () => console.warn(name + " idle connection lost"));
const db = new Kysely({ dialect: new PostgresDialect({ pool }) });

// CallLog frames: magic, signed length, complement, CRC32C, then a JSON row or a completed offset.
const MAGIC = 0x53505001, HEADER = 16, DONE = -8, MAX = 16 * 1024 * 1024;
const crcTable = Uint32Array.from({ length: 256 }, (_, n) => {
  for (let bit = 0; bit < 8; bit++) n = (n >>> 1) ^ ((n & 1) ? 0x82f63b78 : 0);
  return n;
});
function checksum(data) {
  let crc = -1;
  for (const byte of data) crc = (crc >>> 8) ^ crcTable[(crc ^ byte) & 255];
  return (~crc) >>> 0;
}

let fd;
const pending = new Set();
function force() {
  if (fsync) fs.fsyncSync(fd);
}
function read(offset, size) {
  const data = Buffer.allocUnsafe(size);
  for (let n = 0; n < size;) {
    const count = fs.readSync(fd, data, n, size - n, offset + n);
    if (!count) throw new Error("Incomplete call log");
    n += count;
  }
  return data;
}
function frame(offset, end) {
  if (end - offset < HEADER) return null;
  const header = read(offset, HEADER);
  const size = header.readInt32BE(4);
  if (header.readInt32BE(0) !== MAGIC || header.readInt32BE(8) !== ~size ||
      (size !== DONE && (size <= 0 || size > MAX))) throw new Error("Invalid call log frame");
  if (end - offset - HEADER < Math.abs(size)) return null;
  const data = read(offset + HEADER, Math.abs(size));
  if (checksum(data) !== header.readUInt32BE(12)) throw new Error("Damaged call log at " + offset);
  return { data, done: size === DONE };
}
function append(size, data) {
  const offset = fs.fstatSync(fd).size;
  const header = Buffer.alloc(HEADER);
  header.writeInt32BE(MAGIC);
  header.writeInt32BE(size, 4);
  header.writeInt32BE(~size, 8);
  header.writeUInt32BE(checksum(data), 12);
  fs.writeFileSync(fd, Buffer.concat([header, data]));
  return offset;
}
function recover() {
  if (!/^[A-Za-z0-9_.$-]+$/.test(name)) throw new Error("Invalid service name");
  const first = fs.mkdirSync(directory, { recursive: true, mode: 0o700 });
  fd = fs.openSync(path.join(directory, name + ".calls"), "a+", 0o600);
  // flock locks the shared open file description. Closing our fd (also on crash) releases it.
  const lock = spawnSync("flock", ["-n", "3"], { stdio: ["ignore", "ignore", "ignore", fd] });
  if (lock.error) throw lock.error;
  if (lock.status !== 0) throw new Error("Call log already in use: " + name);
  if (fsync) {
    let dir = path.resolve(directory);
    const last = first ? path.dirname(path.resolve(first)) : dir;
    for (;;) {
      const handle = fs.openSync(dir, "r");
      try { fs.fsyncSync(handle); } finally { fs.closeSync(handle); }
      if (dir === last || dir === path.dirname(dir)) break;
      dir = path.dirname(dir);
    }
  }
  const end = fs.fstatSync(fd).size;
  let offset = 0;
  while (offset < end) {
    const entry = frame(offset, end);
    if (!entry) break; // Only the incomplete final frame is disposable.
    if (entry.done) {
      if (!pending.delete(Number(entry.data.readBigInt64BE()))) throw new Error("Unknown call completion");
    } else pending.add(offset);
    offset += HEADER + entry.data.length;
  }
  fs.ftruncateSync(fd, pending.size ? offset : 0);
  force();
}

async function deliver(rows) {
  try {
    // The row count and the multi-row statement belong to the same independent transaction.
    await db.transaction().execute(async (trx) => {
      const result = await trx.insertInto(table).values(rows).executeTakeFirstOrThrow();
      if (result.numInsertedOrUpdatedRows !== BigInt(rows.length))
        throw new Error("Incomplete batch insert");
    });
  } catch (error) {
    if (error.code !== "23505") throw error;
    if (rows.length === 1) return;
    const mid = rows.length >>> 1;
    await deliver(rows.slice(0, mid));
    await deliver(rows.slice(mid));
  }
}

const waiters = new Map();
let timer, running, closed = false;
function notifyIdle() {
  if (pending.size) return;
  for (const [id, timeout] of waiters) {
    clearTimeout(timeout);
    port.postMessage({ id });
  }
  waiters.clear();
}
function schedule(delay, retry = 0) {
  if (!closed && pending.size) timer = setTimeout(() => { running = attempt(retry); }, delay);
}
async function attempt(retry) {
  const offsets = [], rows = [];
  let bytes = 0;
  const end = fs.fstatSync(fd).size;
  for (const offset of pending) {
    const entry = frame(offset, end);
    if (!entry || entry.done) throw new Error("Missing call at " + offset);
    rows.push(JSON.parse(entry.data.toString()));
    offsets.push(offset);
    bytes += entry.data.length;
    if (rows.length === batchSize || bytes >= MAX) break;
  }
  try {
    await deliver(rows);
  } catch (error) {
    if (!retry) console.warn(name + " pending at " + offsets[0], error.code);
    schedule(retry < 6 ? 50 << retry : 10000, retry < 6 ? retry + 1 : 0);
    return;
  }
  for (const offset of offsets) {
    const data = Buffer.alloc(8);
    data.writeBigInt64BE(BigInt(offset));
    append(DONE, data);
    pending.delete(offset);
  }
  if (!pending.size) fs.ftruncateSync(fd, 0);
  force();
  notifyIdle();
  schedule(0);
}

async function shutdown(id) {
  await running;
  fs.closeSync(fd);
  await db.destroy();
  port.postMessage({ id });
}

// A log I/O failure terminates this worker. Never append past a possibly torn frame.
port.on("message", ({ id, action, row }) => {
  if (closed) throw new Error("Closed call log");
  switch (action) {
    case "start":
      recover();
      schedule(0);
      break;
    case "append": {
      const data = Buffer.from(JSON.stringify(row));
      if (!data.length || data.length > MAX) {
        port.postMessage({ id, error: "Invalid call size" });
        return;
      }
      const offset = append(data.length, data);
      force();
      pending.add(offset);
      if (pending.size === 1) schedule(batchMillis);
      break;
    }
    case "idle":
      if (pending.size) {
        waiters.set(id, setTimeout(() => {
          waiters.delete(id);
          port.postMessage({ id, error: name + " still has pending calls" });
        }, 30000));
        return;
      }
      break;
    case "close":
      closed = true;
      clearTimeout(timer);
      void shutdown(id);
      return;
  }
  port.postMessage({ id });
});
