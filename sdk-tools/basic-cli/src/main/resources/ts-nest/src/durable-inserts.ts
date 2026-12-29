import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Worker } from "node:worker_threads";
import type { Kysely } from "kysely";
import type { Database } from "./repository";

type Db = Kysely<Database>;
type Binding = { name: string; table: keyof Database; fsync: string | null };
type Options = { connectionString: string; schema?: string; directory: string };
const options = new WeakMap<Db, Options>();
const applications = new WeakMap<Db, DurableInserts>();

export function configureInserts(db: Db, connectionString: string, schema?: string) {
  options.set(db, { connectionString, schema, directory: process.env["spp.async.dir"] ?? "spp-async" });
}

export function isolateInserts(db: Db) {
  const directory = mkdtempSync(join(tmpdir(), "spp-async-"));
  options.get(db)!.directory = directory;
  return () => rmSync(directory, { recursive: true, force: true });
}

function policy(value: string | null) {
  const raw = value ?? "${spp.async.fsync:true}";
  const placeholder = /^\$\{([^:}]+)(?::([^}]*))?\}$/.exec(raw);
  const resolved = placeholder ? process.env[placeholder[1]] ?? placeholder[2] : raw;
  if (!resolved || !/^(true|false)$/i.test(resolved)) throw new Error("fsync must be true or false");
  return resolved.toLowerCase() === "true";
}

class Writer {
  private readonly worker: Worker;
  private readonly pending = new Map<number, { resolve: () => void; reject: (error: Error) => void }>();
  private sequence = 0;
  private failure?: Error;

  constructor(binding: Binding, config: Options) {
    this.worker = new Worker(join(__dirname, "insert-worker.cjs"), {
      workerData: { ...config, ...binding, fsync: policy(binding.fsync) },
    });
    this.worker.on("message", ({ id, error }) => {
      const call = this.pending.get(id);
      this.pending.delete(id);
      if (error) call?.reject(new Error(error));
      else call?.resolve();
    });
    this.worker.on("error", (error) => this.fail(error));
    this.worker.on("exit", () => this.fail(new Error(binding.name + " writer stopped")));
  }

  private fail(error: Error) {
    if (this.failure) return;
    this.failure = error;
    for (const call of this.pending.values()) call.reject(error);
    this.pending.clear();
  }

  send(action: "start" | "append" | "idle" | "close", row?: object): Promise<void> {
    if (this.failure) return Promise.reject(this.failure);
    return new Promise((resolve, reject) => {
      const id = ++this.sequence;
      this.worker.postMessage({ id, action, row });
      this.pending.set(id, { resolve, reject });
    });
  }

  async close() {
    const timeout = setTimeout(() => this.fail(new Error("Durable insert shutdown timed out")), 30000);
    try {
      if (!this.failure) await this.send("close");
    } finally {
      clearTimeout(timeout);
      await this.worker.terminate();
    }
  }
}

// One ordered continuation per intercepted service and application instance (A-579, A-597).
export class DurableInserts {
  readonly writers = new Map<string, Writer>();
  constructor(private readonly db: Db, private readonly bindings: Binding[]) {}

  async onModuleInit() {
    const config = options.get(this.db);
    if (!config || applications.has(this.db)) throw new Error("Expected a private application database");
    applications.set(this.db, this);
    try {
      for (const binding of this.bindings) {
        const writer = new Writer(binding, config);
        this.writers.set(binding.name, writer);
        await writer.send("start");
      }
    } catch (error) {
      await this.onModuleDestroy();
      throw error;
    }
  }

  async onModuleDestroy() {
    if (applications.get(this.db) === this) applications.delete(this.db);
    const writers = [...this.writers.values()];
    this.writers.clear();
    await Promise.all(writers.map((writer) => writer.close()));
  }
}

export function appendInsert(db: Db, service: string, row: object) {
  const writer = applications.get(db)?.writers.get(service);
  if (!writer) throw new Error("Unbound durable insert " + service);
  return writer.send("append", row);
}

export async function awaitInserts(db: Db) {
  const app = applications.get(db);
  if (!app) throw new Error("Durable inserts are not running");
  await Promise.all([...app.writers.values()].map((writer) => writer.send("idle")));
}
