#!/bin/bash
# usage: garun.sh <wl> <mode> [extra -D...]   (GENAPP readonly scenario chain)
. ~/sppj/perfcs-env.sh
G=${GADIR:-$HOME/sppj/perfcs/ga/.work/w/spp-generated}; WL=$1; MODE=$2; shift 2
O=$HOME/sppj/perfcs/bench/classes-ga
if [ ! -d $O ] || [ $HOME/sppj/perfcs/bench/generic/GenericBench.java -nt $O ]; then rm -rf $O; mkdir -p $O; javac -nowarn -cp $(cat $G/classpath) -d $O $HOME/sppj/perfcs/bench/generic/GenericBench.java; fi
exec taskset -c ${CPUS:-48-55,112-119} java ${JOPTS:--Xms4g -Xmx4g -XX:+UseParallelGC} -cp $(cat $G/classpath):$O -Dtemplates=$HOME/sppj/perfcs/bench/templates -Dwl=$WL -Dmode=$MODE -Dmodel=pilot.spp.genapp.model -Ddomain=genapp -Ddeployment=genappApplication "-Dh2url=jdbc:h2:mem:genapp;DB_CLOSE_DELAY=-1" "$@" perfbench.GenericBench
