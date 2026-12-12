#!/usr/bin/env bash
set -euo pipefail

# Run from the staged benchmark directory on e3 under flock ~/e3-gate.lock.
dir=$(mktemp -d "$PWD/perf.XXXXXXXX")
trap 'rm -r -- "$dir"' EXIT
mkfifo "$dir/control" "$dir/ack"
export IDEM_PERF_DIR="$dir"
java="${IDEM_JAVA:-$HOME/sppj/jdk/current/bin/java}"
read -r -a java_opts <<<"${IDEM_JAVA_OPTS:-}"
taskset -c 2-3 "$java" -Xbatch -Xms3g -Xmx3g -XX:+AlwaysPreTouch \
    -XX:ActiveProcessorCount=2 -Dqservice.lane.drainer=false "${java_opts[@]}" \
    -cp "${IDEM_RUNTIME:-runtime}:bench-classes:push-classes:jars/*" "$@" &
java_pid=$!
for attempt in {1..150}; do
    if [[ -s $dir/tid ]]; then break; fi
    if ! kill -0 "$java_pid" 2>/dev/null; then wait "$java_pid"; exit 1; fi
    sleep .02
done
if [[ ! -s $dir/tid ]]; then kill "$java_pid"; wait "$java_pid" || true; exit 1; fi
if ! taskset -pc 2 "$(<"$dir/tid")" >/dev/null; then
    kill "$java_pid"
    wait "$java_pid" || true
    exit 1
fi
sudo -n perf stat --no-inherit -D -1 --control "fifo:$dir/control,$dir/ack" -x, \
    -e instructions:u,cycles:u,cache-misses:u -t "$(<"$dir/tid")" 2>"$dir/counts" &
perf_pid=$!
result=0
wait -n -p finished "$java_pid" "$perf_pid" || result=$?
if [[ ${finished:-} == "$java_pid" ]]; then
    wait "$perf_pid" || result=$?
elif (( result == 0 )); then
    wait "$java_pid" || result=$?
else
    kill "$java_pid" 2>/dev/null || true
    wait "$java_pid" || true
fi
cat "$dir/counts"
exit "$result"
