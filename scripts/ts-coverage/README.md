# Standalone target coverage

Use the same tab-separated label and source-root manifest as the Spring
coverage scan. Each unit compiles in its own JVM with the selected APP
environment. Both targets use that compiled model. The Spring target collects
diagnostics and ts-nest reports its first emission diagnostic. Compare the
counts of units with zero diagnostics. The raw count of diagnostics across
targets is affected by the different reporting behavior.

Run from the repository root. `PERFCS_HOME` defaults to `target/perfcs` there, as in the
[compiled scenario scripts](../../docs/perf/compiled-scenarios-2026-12-06.md#reproduce).

```sh
: "${PERFCS_HOME:=$PWD/target/perfcs}"
python3 scripts/ts-coverage/run.py \
    sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar \
    "$PERFCS_HOME/spring-coverage/units.tsv" "$PERFCS_HOME/ts-coverage"
```

The output directory contains `out.tsv` with one record per scenario inventory,
compilation result or emission diagnostic, and the individual compiler logs.
The scan measures emission coverage. Use generated project checks to measure
TypeScript compilation and PostgreSQL execution.
