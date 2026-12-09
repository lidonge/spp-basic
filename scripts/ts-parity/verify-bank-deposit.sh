#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 2 ]; then
    printf 'Usage: %s CLI_JAR OUTPUT\n' "$0" >&2
    exit 2
fi

if ! printenv DATABASE_URL >/dev/null; then
    printf 'Set DATABASE_URL to an isolated PostgreSQL 16 database\n' >&2
    exit 2
fi
root=$(cd -- "$(dirname -- "$0")/../.." && pwd)
project="$root/examples/demos/bank-deposit/src"
java -jar "$1" build --target ts-nest --environment develop \
    --source "$project/main/spp" --tests "$project/test/ts-spp" --out "$2"
output=$(cd -- "$2" && pwd)
cp "$project/test/ts/"*.ts "$output/test/"
cp -r "$project/test/resources" "$output/test/"

cd "$output"
node -e 'if (process.versions.node.split(".")[0] !== "22") throw new Error("Use Node 22")'
npm ci --no-audit --no-fund
npm run format
./node_modules/.bin/prettier --check '{src,test}/**/*.ts'
npm run build
./node_modules/.bin/tsc --noEmit --strict --target ES2022 --module esnext \
    --moduleResolution bundler --experimentalDecorators --emitDecoratorMetadata \
    --esModuleInterop --skipLibCheck test/*.ts
./node_modules/.bin/tsc --strict --target ES2022 --module commonjs --moduleResolution node \
    --experimentalDecorators --emitDecoratorMetadata --esModuleInterop --skipLibCheck \
    --rootDir . --outDir .restart test/restart-probe.ts
SPP_WEB_ASSET_DIRECTORY="$project/main/resources/web" npm test -- --reporter=default --reporter=json --outputFile=vitest-results.json
