# Durable background inserts on native Java, Spring MyBatis and NestJS

Use this before hook when a service can acknowledge **acceptance on local disk** and its row can appear later. The worker commits independently. A later rollback or retry of the calling scenario cannot cancel an accepted call. A subsequent read may still see the old data. Choose a stable key across business retries if they should collapse into one row.

## Bind a service

For an ordinary entity Entry with a primary key Entry.no, add the hook beside its existing APP mapping.

```app
technical services { backgroundWrites; }
intercept insertEntry { before: backgroundWrites; }

scope {
    local {
        persist entry insert keys (no) number(entry.no, "EN") insertEntry;
    }
}
```

In the selected PHY environment, bind the implementation.

```phy
technical service backgroundWrites {
    implementation: "com.servpp.service.technical.DurableAsyncService";
    config fsync = "${spp.async.fsync:true}";
}
```

Regenerate and install the same version of appframe. A Spring project with this binding uses JDK 25 for appframe. Unbound projects keep their existing dependencies and Java level. Use the wired native application or the Spring context and close it at shutdown.

The portable binding covers one before hook on a direct single-row insert with one serializable argument. The row must be self-contained, with no quantum updates, participant projections or caller-scoped state. A generated business number is assigned before the snapshot. Supply a unique key if the APP does not assign one. A duplicate key is acknowledged as an already committed insert, so every unique constraint must identify the same logical write. Delivery is at least once. Avoid non-idempotent triggers or other external effects.

## Operation

The PHY binding passes the durability policy to the component at startup. Use `config fsync = "true";` for a fixed policy or the placeholder above for a deployment override. The component accepts only `true` or `false`. An invalid policy fails startup. Without the key it reads the JVM property. Batch tuning stays in the component.

| Property | Default | Meaning |
| --- | --- | --- |
| `spp.async.dir` | `spp-async` | Private persistent directory for this application instance. Use a distinct directory for each process and test deployment. |
| `spp.async.batchSize` | `64` | Maximum rows per batch. Use 1 for immediate single inserts. Choose a limit within the database bind parameter budget for this row width. |
| `spp.async.batchMillis` | `10` | Nonnegative collection delay in milliseconds when the queue first becomes nonempty. Replay and backlog drain immediately. |
| `spp.async.fsync` | `true` | Force log writes and directory creation. Setting false removes the power-loss guarantee. |

On a local filesystem supporting directory sync and file locks, each service owns a locked `<domain>.<service>.calls` file. Protect this directory like the database. It contains JSON arguments in plaintext, with a 16 MiB limit per call. A failed append fails the caller. After append, only the offset enters the pool. The generated continuation reads a fresh argument for each attempt, opens an independent transaction and invokes the insert body directly. The worker drains offsets in append order, including across retries. A delayed retry blocks later rows for that service, even for different keys. Each service has one ordered worker. The former `spp.async.threads` setting no longer controls concurrency. Separate services and application instances commit independently. There is no cross-file ordering or atomicity.

The generated Spring MyBatis and native JDBC continuations combine ordinary mapped rows into a multi-row INSERT. A batch commits before its completion frames are written. A duplicate rolls back the batch. The worker splits it into ordered sub-batches and acknowledges a duplicate only at singleton size. A crash after commit can repeat an INSERT attempt. The unique key guarantees a single stored row. The file is reclaimed when all calls have completed.

At startup, replay starts without waiting for another invocation. An incomplete tail is truncated. A bad header or checksum fails recovery. Keep the log and investigate storage faults before restarting. Disk failure or loss of the application volume requires separate storage protection.

Failures back off from 50 ms to 1.6 s, then pause 10 s before another round. There is no discard limit. Monitor warnings, disk space and pending work. A persistent failure or sustained backlog can grow the file and the in-memory schedule until the application catches up. Drain outstanding calls before changing the mapping, model, service name or directory. Removing a binding does not consume its pending calls.

## Extension and tests

`ProceedingService.bindBatch` receives the generated typed continuation once per application. Its default adapter gives older `bind` implementations a single-row continuation. The hook can complete the before call and run the continuation later from detached data. It must acknowledge only after commit and must not carry a caller connection or a mutable participant into a worker. Generated test fixtures use `awaitProceed()` after requests so that the next assertion sees completed writes. Production calls do not wait for this barrier.

`DurableAsyncServiceTest` exercises a blocked insert, database recovery, two process exits around commit, a torn tail, checksum corruption, a failed head, invalid durability policy and a mixed batch with a duplicate.


## NestJS with PostgreSQL

The same APP and PHY declaration selects a generated Node worker per service.
Use Node 22 on Linux with the `flock` utility on PATH and a local filesystem
supporting directory sync and exclusive locks. Start the app with the generated
`openDatabase` and `createApp` functions. Nest initializes replay before serving
requests and closes the writers at shutdown. Each writer has its own PostgreSQL
connection. Allow for these connections when sizing the deployment.

Use environment variables with the property names in the table above. For example,
`env spp.async.dir=/var/lib/myapp/calls npm start`. The worker acknowledges the
numbered, encoded row after appending it and applying the configured sync policy.
A database error leaves that batch at the head of the log. An I/O failure stops
the writer and requires recovery. The frames carry the Nest storage representation
of each row. Never share a log directory between targets or processes.

Each generated Vitest case uses a private log directory and waits for its writers
after a request. Production callers may observe a delay before a committed row
becomes visible.
