# usage: [N=..] [PROF=1] bian-bench.sh   (REGEN=1 to regenerate; installs appframe not included)
. ~/sppj/perf-env.sh
[ -n "$M2" ] && export MAVEN_OPTS="-Xmx3g -Dmaven.repo.local=$M2"
cd ~/sppj/perf-bian/bian/application
if [ "$REGEN" = 1 ]; then bash ~/sppj/perf-bian-gen.sh >/dev/null 2>&1; fi
PROF=${PROF:-false}; [ "$PROF" = 1 ] && PROF=true
taskset -c ${CPUS:-104-111} nice -n 15 mvn -o -B -Dbian.bench=true -Dbian.profile=$PROF -Dbian.warm=${WARM:-50} -Dbian.bench.n=${N:-1500} -Dbian.mode=local -Dtest=DepositLoopBench -Dsurefire.failIfNoSpecifiedTests=false install 2>&1 | grep -E "BENCH|PROFILE|BUILD|Tests run:|ERROR" | head -${LINES_MAX:-200}
