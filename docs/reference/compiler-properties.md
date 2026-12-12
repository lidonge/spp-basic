# Compiler system properties

Owner rule (A-402): the compiler has no hidden switches. Compiler code (lang,
generator, sdk-tools) reads a `spp.*` JVM system property only if it is listed
here; `CompilerKeysGuardTest` fails otherwise. Optimisations are never selected
by a property: they are APP keys (`app-performance-keys.md`) or APP
`implementation` bindings (`app-collection-bindings.md`). The former
`spp.hostedPush.*` properties are removed; see "Removed generator properties"
in `app-performance-keys.md`.

| Property | Effect |
| --- | --- |
| `spp.environment` | Selects the deployment environment of APP `environment` blocks. Default `develop`. Also the CLI option `--environment`. |
| `spp.spring.skipUnsupportedTests` | Spring target only. When true, test cases the Spring harness cannot express (for example quantum-service unit dispatch) are skipped and listed in the emit report instead of failing the build. Default false. Also env SPP_SPRING_SKIP_UNSUPPORTED_TESTS. |
| `spp.rule.` | Prefix: `spp.rule.<rule>=warning` turns a named migration rule error into a warning. |
| `spp.lint.` | Prefix: `spp.lint.<key>` sets a numeric lint threshold of the review lint. |
| `spp.lint.strict` | `true` makes lint findings errors. |
| `spp.straight.debug` | Prints the straight-line scenario path decisions of the compiler. Diagnostic only; output is unchanged. |
| `spp.migrate.allLiterals` | `spp-migrate` tool: rewrite every literal, not only the ambiguous ones. |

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
