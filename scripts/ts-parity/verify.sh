#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -lt 4 ] || [ "$#" -gt 5 ]; then
    printf 'Usage: %s CLI_JAR SOURCE TESTS OUTPUT [ENVIRONMENT]\n' "$0" >&2
    exit 2
fi

cli=$1
source_root=$2
test_root=$3
output=$4
environment=${5:-develop}
: "${DATABASE_URL:?Set DATABASE_URL to an isolated PostgreSQL 16 database}"
node -e 'if (process.versions.node.split(".")[0] !== "22") throw new Error("Use Node 22")'

args=(build --target ts-nest --environment "$environment" --source "$source_root" --out "$output")
if [ -d "$test_root" ]; then
    args+=(--tests "$test_root")
fi
java -jar "$cli" "${args[@]}"
if [ ! -d "$test_root" ]; then
    printf 'No .spptest directory at %s\n' "$test_root" >&2
    exit 2
fi

cd "$output"
npm ci --no-audit --no-fund
npm run format
./node_modules/.bin/prettier --check '{src,test}/**/*.ts'
npm run build
./node_modules/.bin/tsc --noEmit --strict --target ES2022 --module esnext \
    --moduleResolution bundler --experimentalDecorators --emitDecoratorMetadata \
    --esModuleInterop --skipLibCheck test/*.ts

node --input-type=module <<'NODE'
import { Client } from "pg";
const client = new Client({ connectionString: process.env.DATABASE_URL });
await client.connect();
try {
  const { rows: [row] } = await client.query("SHOW server_version_num");
  if (Math.trunc(Number(row.server_version_num) / 10000) !== 16)
    throw new Error("Use PostgreSQL 16");
  console.log("PostgreSQL server_version_num", row.server_version_num);
} finally {
  await client.end();
}
NODE
npm test -- --reporter=default --reporter=json --outputFile=vitest-results.json
