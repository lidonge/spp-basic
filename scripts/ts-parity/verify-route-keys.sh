#!/usr/bin/env bash
set -euo pipefail

# HTTP check of keys reached through a reference (route-keys fixture and Petstore) on Spring and NestJS.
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

build_pair() {
    local source=$1 out=$2
    java -jar "$cli" build --target spring-mybatis --source "$source" --out "$out/java"
    java -jar "$cli" build --target ts-nest --source "$source" --out "$out/ts"
    mvn -B -ntp -f "$out/java/pom.xml" -DskipTests package
    npm --prefix "$out/ts" ci --no-audit --no-fund
    npm --prefix "$out/ts" run build
    cp "$out"/java/target/*.jar "$out/spring.jar"
}

build_pair "$root/sdk-tools/basic-cli/src/test/resources/route-keys" "$work/keys"
build_pair "$root/examples/demos/petstore/src/main/spp" "$work/petstore"
cd "$work"
node --test "$root/scripts/ts-parity/route-keys.test.mjs"
