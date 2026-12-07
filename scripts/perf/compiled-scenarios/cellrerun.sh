#!/bin/bash
# Rerun posting / after / PG synchronous_commit=off with CPU + disk gates. Pauses this agent's own regression meanwhile.
cd ~/sppj/perfcs/bench; L=results/cell-rerun.txt
REG=$(pgrep -f "perfcs/fullreg.sh" | head -1); PG=$( [ -n "$REG" ] && ps -o pgid= -p $REG | tr -d ' ')
[ -n "$PG" ] && kill -STOP -- -$PG && echo "# paused own regression pgid=$PG" >> $L
sleep 5
docker exec perfcs-pg16 psql -q -U perfcs -d carddemo -c "alter system set synchronous_commit=off" -c "select pg_reload_conf()" >/dev/null
echo "# PG settings: $(docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select string_agg(name||'='||setting, ', ' order by name) from pg_settings where name in ('synchronous_commit','fsync','wal_sync_method')")" >> $L
for attempt in 1 2; do
  ./idle.sh $L "cell pre"; ./diskgate.sh $L "cell pre"
  ( sleep 25; echo "# pg_stat_activity during run:" >> $L; docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select state, wait_event_type, wait_event, count(*) from pg_stat_activity where datname='carddemo' group by 1,2,3 order by 4 desc" | sed 's/^/#   /' >> $L ) &
  IDLELOG=$L CLIJAR=~/sppj/perfcs/jars/opt5.jar SUFFIX=-fin ./matrix.sh cell-pgoff-after-posting posting gen pg >/dev/null
  ./diskgate.sh $L "cell post"
done
grep RESULT results/cell-pgoff-after-posting.txt >> $L
docker exec perfcs-pg16 psql -q -U perfcs -d carddemo -c "alter system set synchronous_commit=on" -c "select pg_reload_conf()" >/dev/null
[ -n "$PG" ] && kill -CONT -- -$PG && echo "# resumed own regression" >> $L
echo "# CELL DONE $(date -Is)" >> $L
