# Compiler system properties

Owner rule: the compiler has no hidden switches. Compiler code (lang,
generator, sdk-tools) reads a `spp.*` JVM system property only if it is listed
here; `CompilerKeysGuardTest` fails otherwise. Optimisations are never selected
by a property: they are APP keys (`app-performance-keys.md`) or APP
`implementation` bindings (`app-collection-bindings.md`). The former
`spp.hostedPush.*` properties are removed; see "Removed generator properties"
in `app-performance-keys.md`.

| Property | Effect |
| --- | --- |
| `spp.environment` | Selects the deployment environment of APP `environment` blocks. Default `develop`. Also the CLI option `--environment`. |
| `spp.quietOptionalEnhancements` | Default `false`. The Basic CLI sets this to `true` for `run` and `check` unless `--verbose` is given. Suppresses optional enhancement warnings on the console while preserving structured diagnostics. |
| `spp.allowQuantumIntercept` | Default `false`. Set `true` (CLI `--allow-quantum-intercept`, Maven generator `allowQuantumIntercept`) to allow explicit APP bindings to observe quantum updates and their delegates. Hooks must be noncritical and declare `QUANTUM_OBSERVER`. |
| `spp.spring.skipUnsupportedTests` | Spring target only. Set to `true` or set `SPP_SPRING_SKIP_UNSUPPORTED_TESTS=true` to omit unsupported test cases and list their names and reasons in `skippedTests` in the emit report. By default, unsupported tests fail the build. |
| `spp.rule.` | Prefix: `spp.rule.<rule>=warning` turns a named migration rule error into a warning, `error` makes a migration warning an error. The CLI forwards every `spp.rule.*` property to the compiler worker process (rule names with a hyphen such as `require-enum` and `P0-a` included). |
| `spp.rule.QUANTUM_UPDATE_STATEMENT` | Default (until every corpus member is migrated): non-transfer statements inside a quantum update are a migration warning and such a body keeps the legacy running reads. `error` makes them a compile error. |
| `spp.lint.` | Prefix: `spp.lint.<key>` sets a numeric lint threshold of the review lint. |
| `spp.lint.strict` | `true` makes lint findings errors. |
| `spp.rule.QUANTUM_AMOUNT_READS_POSITION` | Default `error`: a quantum update that reads any quantum position (transferred or not) in an amount or condition (if/loop condition, for-each or pick collection, pick key; directly or via a block-local variable, alias or element; also `check(...)` on a position the update does not transfer) is a compile error; push group members included. `warning` makes it a migration warning, except for an amount that reads an untransferred position in an update the generator has no code shape for, which stays an error. |
| `spp.rule.CALC_BEFORE_QUANTUM` | `error` makes a calculate before a later quantum update in the same transaction a compile error. The default is a migration warning. |
| `spp.migrate.allLiterals` | `spp-migrate` tool: rewrite every literal, not only the ambiguous ones. |

Internal process protocol, not a switch and not for users to set: `spp.worker.result` is the absolute path of the file in
which a compiler worker JVM publishes its result. The CLI sets it when it starts the worker (`LocalCompiler.startWorker`),
so JVM log lines on stdout cannot corrupt the result. A worker started without it exits with code 3.

Not compiler switches, and so not listed above: the JDK properties (`java.*`), the user-chosen names of `${name:default}`
placeholders in PHY values, and the forwarding of the `spp.lint.*` family to the compiler worker JVM.

## Runtime diagnostic properties (appframe, not compiler)

Read by the local scenario runtime, never by the compiler. They only switch the
runtime's internal bean access back to the slower reference path; results are
identical either way.

| Property | Effect |
| --- | --- |
| `spp.copy.verify` | `true` runs the fast participant copy and the Jackson copy side by side and fails on any difference. Test use. |
| `spp.copy.fast.off` | `true` always uses the Jackson copy for participant copies. |
| `spp.access.reflective` | `true` uses reflection instead of generated accessors for bean getters and setters. |
