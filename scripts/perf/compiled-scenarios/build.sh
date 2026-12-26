#!/bin/bash
# usage: build.sh <gendir>
. "$(dirname -- "$0")/paths.sh" || exit 1
load_bench_env
G=${1:?Specify the generated directory}
GCP=$(cat "$G/classpath") || exit 1
O="$PERFCS_HOME/bench/classes-$(basename "$G")"
rm -rf -- "$O" && mkdir -p "$O" || exit 1
javac -nowarn -cp "$GCP:$M2/com/zaxxer/HikariCP/5.1.0/HikariCP-5.1.0.jar" -d "$O" "$BENCH_DIR"/*.java
