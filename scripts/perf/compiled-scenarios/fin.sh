#!/bin/bash
# Final publishable matrix. results/final.txt
cd ~/sppj/perfcs/bench; OUT=results/final.txt; J=~/sppj/perfcs/jars
idle() { ./idle.sh $OUT "$1"; }
export IDLELOG=results/final.txt
pgset() { docker exec perfcs-pg16 psql -q -U perfcs -d carddemo -c "alter system set synchronous_commit=$1" -c "select pg_reload_conf()" >/dev/null
  echo "# PG $(docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select version()" | cut -c1-16) settings: $(docker exec perfcs-pg16 psql -tA -U perfcs -d carddemo -c "select string_agg(name||'='||setting, ', ' order by name) from pg_settings where name in ('synchronous_commit','fsync','wal_sync_method','shared_buffers','max_connections','full_page_writes')")" >> $OUT; }
rm -f results/fin-*.txt; echo "# FINAL $(date -Is) uptime: $(uptime)" >> $OUT
echo "# HW: 2x AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM, JDK 25, Linux $(uname -r); JVM pinned 48-55,112-119; PG container cpuset 56-63,120-127" >> $OUT
for cfg in h2 pgon pgoff; do
  db=h2; [ $cfg != h2 ] && db=pg
  [ $cfg = pgon ] && pgset on; [ $cfg = pgoff ] && pgset off
  idle "$cfg-floor"; SUFFIX=-fin ./matrix.sh fin-$cfg-floor "" floor $db >/dev/null; cat results/fin-$cfg-floor.txt | grep RESULT | sed "s/^/[$cfg floor] /" >> $OUT
  idle "$cfg-before"; CLIJAR=$J/base.jar SUFFIX=-base ./matrix.sh fin-$cfg-before "" gen $db >/dev/null; grep -E "RESULT|Exception" results/fin-$cfg-before.txt | sed "s/^/[$cfg before] /" >> $OUT
  idle "$cfg-after"; CLIJAR=$J/opt5.jar SUFFIX=-fin ./matrix.sh fin-$cfg-after "" gen $db >/dev/null; grep -E "RESULT|Exception" results/fin-$cfg-after.txt | sed "s/^/[$cfg after] /" >> $OUT
done
pgset on
for v in base fin; do idle "ga-$v"; for w in gaadd gainq; do for m in gen; do
  GADIR=$HOME/sppj/perfcs/ga/.work/w/spp-generated-$v ./garun.sh $w $m -Dthreads=1,4,16,64 -Dsecs=8 -Dwarm=3 -Dglobalwarm=8 2>&1 | grep -E "RESULT|VERIFY|Exception" | sed "s/^/[ga $v] /" >> $OUT
done; done; done
idle ga-floor; for w in gaadd gainq; do ./garun.sh $w floor -Dthreads=1,4,16,64 -Dsecs=8 -Dwarm=3 -Dglobalwarm=8 2>&1 | grep RESULT | sed "s/^/[ga floor] /" >> $OUT; done
echo "# FINAL END $(date -Is) uptime: $(uptime)" >> $OUT
