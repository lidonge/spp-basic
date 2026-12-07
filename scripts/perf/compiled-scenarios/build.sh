#!/bin/bash
# usage: build.sh <gendir>
. ~/sppj/perfcs-env.sh
G=$1; O=$HOME/sppj/perfcs/bench/classes-$(basename $G); rm -rf $O; mkdir -p $O
javac -nowarn -cp $(cat $G/classpath):$M2/com/zaxxer/HikariCP/5.1.0/HikariCP-5.1.0.jar -d $O $HOME/sppj/perfcs/bench/*.java 2>&1 | grep -v "^Note:" 
