#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 1 ]; then
    printf 'Usage: %s CLI_JAR\n' "$0" >&2
    exit 2
fi

: "${DATABASE_URL:?Set DATABASE_URL to an isolated PostgreSQL 16 database}"
node -e 'if (process.versions.node.split(".")[0] !== "22") throw new Error("Use Node 22")'
root=$(cd -- "$(dirname -- "$0")/../.." && pwd)
cli=$(realpath -- "$1")
mkdir -p "$root/target"
work=$(mktemp -d "$root/target/spp-ts-tutorial.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT

build_pair() {
    local name=$1 source=$2
    java -jar "$cli" build --target spring-mybatis --source "$source" --out "$work/$name-java"
    java -jar "$cli" build --target ts --source "$source" --out "$work/$name-ts"
    npm --prefix "$work/$name-ts" ci --no-audit --no-fund
    npm --prefix "$work/$name-ts" run build
}

build_pair tutorial "$root/sdk-tools/samples/tutorial/src/main/spp"
mvn -B -ntp -f "$work/tutorial-java/pom.xml" package
SPP_PARITY_SPRING_JAR="$work/tutorial-java/target/ledger-1.0.0.jar" \
SPP_PARITY_NEST_PROJECT="$work/tutorial-ts" \
    node --test "$root/scripts/ts-parity/tutorial.test.mjs"

# The first tutorial has no database operations. Run the repository query and
# LOCAL transfer cases from the SDK on both targets against their native stores.
fixtures="$root/sdk-tools/basic-cli/src/test/resources"
for fixture in ts-general-queries spring-mybatis/transfer; do
    name=${fixture##*/}
    build_pair "$name" "$fixtures/$fixture"
    mvn -B -ntp -f "$work/$name-java/pom.xml" test
    npm --prefix "$work/$name-ts" test
done
