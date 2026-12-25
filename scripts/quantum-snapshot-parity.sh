#!/usr/bin/env bash
# Cross-backend check for the quantum snapshot rule: the same .spptest (sdk-tools/basic-cli/src/test/resources/quantum-snapshot) runs on the
# Spring/MyBatis target (H2, mvn test) and the TypeScript target (PostgreSQL 16, vitest). The native backend runs it in
# QuantumSnapshotBackendsTest. The two loop fixtures (balance-dependent collection amounts) are refused by the Spring
# target with its documented build error (asserted there), so they run on TS only; quantum-snapshot-loop-scalar covers a scalar origin shared by every iteration. Usage: DATABASE_URL=postgres://... scripts/quantum-snapshot-parity.sh CLI_JAR WORKDIR [MVN_ARGS...]
set -euo pipefail
cli=$1; work=$2; shift 2
: "${DATABASE_URL:?Set DATABASE_URL to an isolated PostgreSQL 16 database}"
here=$(cd "$(dirname "$0")/.." && pwd)
for fixture in quantum-snapshot quantum-snapshot-loop quantum-snapshot-loop-scalar; do
    source=$here/sdk-tools/basic-cli/src/test/resources/$fixture
    rm -rf "$work/$fixture"; mkdir -p "$work/$fixture"
    java -jar "$cli" build --target ts-nest --environment testing --source "$source" --tests "$source" --out "$work/$fixture/ts"
    (cd "$work/$fixture/ts" && npm ci --no-audit --no-fund && npm run build && npm test)
    if [ "$fixture" = quantum-snapshot ]; then
        java -jar "$cli" build --target spring-mybatis --environment testing --source "$source" --tests "$source" --out "$work/$fixture/spring"
        (cd "$work/$fixture/spring" && mvn -q "$@" test)
    fi
done
