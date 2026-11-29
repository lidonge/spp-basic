# usage: [REBUILD=1] [OPEX_N=] [OPEX_WARM=] [OPEX_PROFILE=1] opex-bench.sh
export JAVA_HOME=$HOME/sppj/jdk/current
export PATH=$JAVA_HOME/bin:$HOME/sppj/jdk/maven/bin:$PATH
export MAVEN_OPTS="-Xmx3g -Dmaven.repo.local=${M2:-/home/lidong/sppj/m2/basic-perf-opex}"
cd ~/sppj/basic-perf-opex
T="taskset -c ${CPUS:-104-111} nice -n 15"
if [ "$REBUILD" = 1 ]; then $T mvn -o -B -q -pl appframe,generator -am install -DskipTests 2>&1 | grep -E "ERROR|BUILD" | head; fi
$T mvn -o -B -pl generator -Dopex.bench=true -Dtest=OpexPerfBench -Dsurefire.failIfNoSpecifiedTests=false surefire:test 2>&1 | grep -E "BENCH|PROFILE|Tests run:|ERROR|BUILD" | head -${LINES_MAX:-100}
