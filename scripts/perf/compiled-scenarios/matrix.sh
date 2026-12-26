#!/bin/bash
# usage: [CLIJAR=jar] [SUFFIX=-opt] [IDLELOG=file] matrix.sh <label> [workloads] [modes] [dbs]   -> results/<label>.txt
L=$1; WLS=${2:-"billpay posting acctupd txnadd"}; MODES=${3:-"floor gen"}; DBS=${4:-"pg"}
[ "$DBS" = pg ] || { echo "Only PostgreSQL (pg) is supported" >&2; exit 2; }
. "$(dirname -- "$0")/paths.sh" || exit 1
mkdir -p "$PERFCS_HOME/bench/results" && cd "$PERFCS_HOME/bench" || exit 1
OUT=results/$L.txt; IL=${IDLELOG:-$OUT}
echo "# $L $(date -Is) cli=${CLIJAR:-target} suffix=${SUFFIX:-} uptime: $(uptime)" >> $OUT
for db in $DBS; do
  G=$PERFCS_HOME/cd-pg/.pilot-scratch/generated-pg$SUFFIX
  for w in $WLS; do for m in $MODES; do
    for attempt in 1 2 3 4 5; do
      [ $db = pg ] && docker exec perfcs-pg16 psql -q -U perfcs -d carddemo -c "do \$\$ begin if to_regclass('saga_log') is not null then truncate saga_log, carddemo_movements, carddemo_positions, spp_object_snapshot; end if; end \$\$" >/dev/null 2>&1
      [ -n "$IDLELOG" ] && "$BENCH_DIR/idle.sh" $IL "$L $w pre"
      R=$("$BENCH_DIR/run.sh" "$G" $w $m $db -Dthreads=${THREADS:-1,4,16,64} -Dsecs=${SECS:-8} -Dwarm=${WARM:-3} -Dglobalwarm=${GW:-8} 2>&1 | grep -E "RESULT|ERRORS|Exception")
      if [ -z "$IDLELOG" ] || "$BENCH_DIR/idle.sh" $IL "$L $w post" once; then break; fi
      echo "# DISCARDED (contention after run) $L $w attempt $attempt" >> $IL
    done
    echo "$R" | sed "s/^/[$L] /" | tee -a $OUT
  done; done
done
echo "# end $(date -Is) uptime: $(uptime)" >> $OUT
