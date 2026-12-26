#!/bin/bash
# usage: idle.sh <logfile> <tag> [once]  -> waits until node6-7 < 8% busy (or samples once; exit 1 if busy)
. "$(dirname -- "$0")/paths.sh" || exit 1
while :; do
  b=$(python3 "$BENCH_DIR/busy.py")
  echo "# $(date -Is) $2 node6-7 busy=${b}% load: $(cut -d' ' -f1-3 /proc/loadavg)" >> $1
  python3 -c "import sys; sys.exit(0 if float('$b')<8 else 1)" && exit 0
  echo "# CONTENTION: $(ps -eo pid,psr,pcpu,comm --sort=-pcpu | awk '$2>=48&&$2<=63||$2>=112' | head -5 | tr '\n' ';')" >> $1
  [ "$3" = once ] && exit 1
  sleep 30
done
