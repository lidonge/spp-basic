#!/usr/bin/env bash
# Usage: heavy.sh -- scripts/verify-opex-r2.sh SLICE1_DIR OQE_GOLDEN_DIR MAVEN_REPO
set -euo pipefail

basic=$(cd -- "$(dirname -- "$0")/.." && pwd)
slice=$(realpath "${1:?slice1 comparison directory}")
golden=$(realpath "${2:?OQE golden fixture directory}")
maven_repo=$(realpath "${3:?Basic Maven repository}")
work=$(mktemp -d "$basic/opex-r2-replay.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/cases" "$work/traces" "$work/tmp"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djava.io.tmpdir=$work/tmp"

cat > "$work/cases/index.txt" <<'CASES'
s01-maker-taker-one-level
s02-sweep-levels
s03-partial-fill-then-rest
s05-cancel-resting
s06-buyer-as-maker
s10-gateway-rejections
s12-fifo-same-price
cancel-improved-bid-remainder
s1-terminal-release-after-improved-partial-gtc
s04-ioc-remainder-cancel
s2-limit-ioc-multilevel-sweep
s2-limit-ioc-both-sides-full-and-empty
s2-admission-precedence
s2-fok-rejection
CASES

while IFS= read -r name; do
    fixture="$slice/cases/$name.json"
    [[ -f "$fixture" ]] || fixture="$golden/scenarios/$name.json"
    cp -- "$fixture" "$work/cases/$name.json"
    cp -- "$slice/evidence/$name.opex.trace" "$work/traces/$name.opex.trace"
done < "$work/cases/index.txt"

mvn -B -ntp -f "$basic/pom.xml" -Pbasic -pl :generator -am \
    "-Dmaven.repo.local=$maven_repo" -Dtest=OpexLocalRuntimeTest \
    -Dsurefire.failIfNoSpecifiedTests=false "-Dopex.replay.cases=$work/cases" test

python3 "$slice/compare.py" "$work/cases" "$golden" "$work/traces" --opex-source "$slice/../src"
python3 - "$slice/evidence" "$work" <<'PY'
import json
from pathlib import Path
import sys

evidence, work = map(Path, sys.argv[1:])

def normalized(path):
    rows = [json.loads(line) for line in path.read_text().splitlines()]
    for row in rows:
        row["raw"].pop("flow", None)
    return [json.dumps(row, sort_keys=True, separators=(",", ":")).encode("utf-8") for row in rows]

count = 0
for index, case in enumerate((work / "cases/index.txt").read_text().splitlines(), 1):
    old = normalized(evidence / f"{case}.oqe.trace")
    local = normalized(work / "traces" / f"{case}.oqe.trace")
    assert len(old) == len(local), f"{case}: expected {len(old)} commands, got {len(local)}"
    for step, (expected, actual) in enumerate(zip(old, local), 1):
        assert expected == actual, f"{case} step {step}\nexpected {expected.decode()}\nactual   {actual.decode()}"
    count += len(local)
    if index == 9:
        assert count == 37
        print(f"Slice 1: {index} cases / {count} commands, normalized OQE bytes match")
print(f"With IOC, admission precedence and FOK rejection coverage: {index} cases / {count} commands, normalized OQE bytes match")
PY
