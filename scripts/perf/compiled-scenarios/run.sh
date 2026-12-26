#!/bin/bash
# usage: [CLIJAR=jar] run.sh <gendir> <wl> <mode> <db> [extra -D...]
. "$(dirname -- "$0")/paths.sh" || exit 1
load_bench_env
G=$1; shift; WL=$1; MODE=$2; DB=$3; shift 3
GCP=$(cat "$G/classpath") || exit 1
if [[ -n "$CLIJAR" ]]; then
  IFS=: read -ra jars <<< "$GCP"
  for i in "${!jars[@]}"; do
    case ${jars[i]} in
      */spp-basic-cli-1.0-SNAPSHOT.jar|"$PERFCS_HOME"/jars/*.jar) jars[i]=$CLIJAR ;;
    esac
  done
  GCP=$(IFS=:; echo "${jars[*]}")
fi
CP=$GCP:$PERFCS_HOME/bench/classes-$(basename "$G"):$M2/org/postgresql/postgresql/42.7.3/postgresql-42.7.3.jar:$M2/com/zaxxer/HikariCP/5.1.0/HikariCP-5.1.0.jar:$M2/org/slf4j/slf4j-api/2.0.13/slf4j-api-2.0.13.jar
exec taskset -c ${CPUS:-48-55,112-119} java ${JOPTS:--Xms4g -Xmx4g -XX:+UseParallelGC} -Dspp.jdbc.pool.maxSize=${POOL:-32} -Dpool=${POOL:-32} -cp "$CP" -Dtemplates="$PERFCS_HOME/bench/templates" -Dwl=$WL -Dmode=$MODE -Ddb=$DB "$@" demo.carddemo.CdBench
