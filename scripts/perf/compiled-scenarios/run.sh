#!/bin/bash
# usage: [CLIJAR=jar] run.sh <gendir> <wl> <mode> <db> [extra -D...]
. ~/sppj/perfcs-env.sh
G=$1; shift; WL=$1; MODE=$2; DB=$3; shift 3
BASECLI=$HOME/sppj/basic-perfcs/sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar
GCP=$(cat $G/classpath); [ -n "$CLIJAR" ] && GCP=$(echo "$GCP" | tr ":" "\n" | sed -E "s#^.*(spp-basic-cli-1.0-SNAPSHOT|perfcs/jars/[a-z0-9]+)\.jar\$#$CLIJAR#" | paste -sd:)
CP=$GCP:$HOME/sppj/perfcs/bench/classes-$(basename $G):$M2/org/postgresql/postgresql/42.7.3/postgresql-42.7.3.jar:$M2/com/zaxxer/HikariCP/5.1.0/HikariCP-5.1.0.jar:$M2/org/slf4j/slf4j-api/2.0.13/slf4j-api-2.0.13.jar
exec taskset -c ${CPUS:-48-55,112-119} java ${JOPTS:--Xms4g -Xmx4g -XX:+UseParallelGC} -Dspp.jdbc.pool.maxSize=${POOL:-32} -Dpool=${POOL:-32} -cp $CP -Dtemplates=$HOME/sppj/perfcs/bench/templates -Dwl=$WL -Dmode=$MODE -Ddb=$DB "$@" demo.carddemo.CdBench
