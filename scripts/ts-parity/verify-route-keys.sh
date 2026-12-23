#!/usr/bin/env bash
set -euo pipefail

# HTTP check of keys reached through a reference (route-keys fixture) on Spring and NestJS.
if [ "$#" -ne 1 ]; then
    printf 'Usage: %s CLI_JAR\n' "$0" >&2
    exit 2
fi

: "${DATABASE_URL:?Set DATABASE_URL to an isolated PostgreSQL 16 database}"
node -e 'if (process.versions.node.split(".")[0] !== "22") throw new Error("Use Node 22")'
root=$(cd -- "$(dirname -- "$0")/../.." && pwd)
cli=$(realpath -- "$1")
mkdir -p "$root/target"
work=$(mktemp -d "$root/target/spp-route-keys.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT

source="$root/sdk-tools/basic-cli/src/test/resources/route-keys"
java -jar "$cli" build --target spring-mybatis --source "$source" --out "$work/java"
java -jar "$cli" build --target ts-nest --source "$source" --out "$work/ts"
mvn -B -ntp -f "$work/java/pom.xml" -DskipTests package
npm --prefix "$work/ts" ci --no-audit --no-fund
npm --prefix "$work/ts" run build
jar=$(find "$work/java/target" -maxdepth 1 -name '*.jar' ! -name 'original-*' | head -1)
SPP_ROUTE_KEYS_SPRING_JAR="$jar" SPP_ROUTE_KEYS_NEST_PROJECT="$work/ts" \
    node --test "$root/scripts/ts-parity/route-keys.test.mjs"
