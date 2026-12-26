#!/bin/bash
# Rerun posting / after / PG synchronous_commit=off with CPU + disk gates. Pause any competing regression before running.
. "$(dirname -- "$0")/paths.sh" || exit 1
mkdir -p "$PERFCS_HOME/bench/results" && cd "$PERFCS_HOME/bench" || exit 1
L=results/cell-rerun.txt
sleep 5
docker exec perfcs-pg16 psql -q -U perfcs -d carddemo -c "alter system set synchronous_commit=off" -c "select pg_reload_conf()" >/dev/null
echo "# PG settings: $(docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select string_agg(name||'='||setting, ', ' order by name) from pg_settings where name in ('synchronous_commit','fsync','wal_sync_method')")" >> $L
for attempt in 1 2; do
  "$BENCH_DIR/idle.sh" $L "cell pre"; "$BENCH_DIR/diskgate.sh" $L "cell pre"
  ( sleep 25; echo "# pg_stat_activity during run:" >> $L; docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select state, wait_event_type, wait_event, count(*) from pg_stat_activity where datname='carddemo' group by 1,2,3 order by 4 desc" | sed 's/^/#   /' >> $L ) &
  IDLELOG=$L CLIJAR=$PERFCS_HOME/jars/opt5.jar SUFFIX=-fin "$BENCH_DIR/matrix.sh" cell-pgoff-after-posting posting gen pg >/dev/null
  "$BENCH_DIR/diskgate.sh" $L "cell post"
done
grep RESULT results/cell-pgoff-after-posting.txt >> $L
docker exec perfcs-pg16 psql -q -U perfcs -d carddemo -c "alter system set synchronous_commit=on" -c "select pg_reload_conf()" >/dev/null
echo "# CELL DONE $(date -Is)" >> $L
