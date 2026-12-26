#!/bin/bash
# Final publishable matrix. results/final.txt
. "$(dirname -- "$0")/paths.sh" || exit 1
mkdir -p "$PERFCS_HOME/bench/results" && cd "$PERFCS_HOME/bench" || exit 1
OUT=results/final.txt; J=$PERFCS_HOME/jars
idle() { "$BENCH_DIR/idle.sh" $OUT "$1"; }
export IDLELOG=results/final.txt
pgset() { docker exec perfcs-pg16 psql -q -U perfcs -d carddemo -c "alter system set synchronous_commit=$1" -c "select pg_reload_conf()" >/dev/null
  echo "# PG $(docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select version()" | cut -c1-16) settings: $(docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select string_agg(name||'='||setting, ', ' order by name) from pg_settings where name in ('synchronous_commit','fsync','wal_sync_method','shared_buffers','max_connections','full_page_writes')")" >> $OUT; }
rm -f results/fin-*.txt; echo "# FINAL $(date -Is) uptime: $(uptime)" >> $OUT
echo "# HW: 2x AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM, JDK 25, Linux $(uname -r); JVM pinned 48-55,112-119; PG container cpuset 56-63,120-127" >> $OUT
for cfg in pgon pgoff; do
  db=pg
  [ $cfg = pgon ] && pgset on; [ $cfg = pgoff ] && pgset off
  idle "$cfg-floor"; SUFFIX=-fin "$BENCH_DIR/matrix.sh" fin-$cfg-floor "" floor $db >/dev/null; cat results/fin-$cfg-floor.txt | grep RESULT | sed "s/^/[$cfg floor] /" >> $OUT
  idle "$cfg-before"; CLIJAR=$J/base.jar SUFFIX=-base "$BENCH_DIR/matrix.sh" fin-$cfg-before "" gen $db >/dev/null; grep -E "RESULT|Exception" results/fin-$cfg-before.txt | sed "s/^/[$cfg before] /" >> $OUT
  idle "$cfg-after"; CLIJAR=$J/opt5.jar SUFFIX=-fin "$BENCH_DIR/matrix.sh" fin-$cfg-after "" gen $db >/dev/null; grep -E "RESULT|Exception" results/fin-$cfg-after.txt | sed "s/^/[$cfg after] /" >> $OUT
done
echo "# FINAL END $(date -Is) uptime: $(uptime)" >> $OUT
