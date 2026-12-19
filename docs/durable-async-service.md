# Durable background inserts on native Java and Spring MyBatis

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
}
```

Regenerate and install the same version of appframe. A Spring project with this binding uses JDK 25 for appframe. Unbound projects keep their existing dependencies and Java level. Use the wired native application or the Spring context and close it at shutdown.

The portable binding covers one before hook on a direct single-row insert with one serializable argument. The row must be self-contained, with no quantum updates, participant projections or caller-scoped state. A generated business number is assigned before the snapshot. Supply a unique key if the APP does not assign one. A duplicate key is acknowledged as an already committed insert, so every unique constraint must identify the same logical write. Delivery is at least once. Avoid non-idempotent triggers or other external effects.

## Operation

Set JVM system properties on the application. The component reads them at startup.

| Property | Default | Meaning |
| --- | --- | --- |
| `spp.async.dir` | `spp-async` | Private persistent directory for this application instance. Use a distinct directory for each process and test deployment. |
| `spp.async.threads` | `2` | Positive worker count per service. Several workers can complete out of order. |
| `spp.async.fsync` | `true` | Force log writes and directory creation. Setting false removes the power-loss guarantee. |

On a local filesystem supporting directory sync and file locks, each service owns a locked `<domain>.<service>.calls` file. Protect this directory like the database. It contains JSON arguments in plaintext, with a 16 MiB limit per call. A failed append fails the caller. After append, only the offset enters the pool. The generated continuation reads a fresh argument for each attempt, opens an independent transaction and invokes the insert body directly. A committed insert or duplicate produces a completion frame. The file is reclaimed when all calls have completed.

At startup, replay starts without waiting for another invocation. An incomplete tail is truncated. A bad header or checksum fails recovery. Keep the log and investigate storage faults before restarting. Disk failure or loss of the application volume requires separate storage protection.

Failures back off from 50 ms to 1.6 s, then pause 10 s before another round. There is no discard limit. Monitor warnings, disk space and pending work. A persistent failure or sustained backlog can grow the file and the in-memory schedule until the application catches up. Drain outstanding calls before changing the mapping, model, service name or directory. Removing a binding does not consume its pending calls.

## Extension and tests

`ProceedingService.bind` receives the generated typed continuation once per application. The hook can complete the before call and run the continuation later from detached data. It must acknowledge only after commit and must not carry a caller connection or a mutable participant into a worker. Generated test fixtures use `awaitProceed()` after requests so that the next assertion sees completed writes. Production calls do not wait for this barrier.

`DurableAsyncServiceTest` exercises a blocked insert, database recovery, two process exits around commit, a torn tail and checksum corruption.
