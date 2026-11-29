# before/after alternating, 3 rounds each. before = M2 base repo.
for i in 1 2 3; do
  echo -n "before: "; M2=$HOME/sppj/m2/basic-perf-base CPUS=44-47 WARM=${WARM:-300} N=${N:-600} bash ~/sppj/perf-bian-bench.sh | grep "BENCH mode"
  echo -n "after:  "; CPUS=44-47 WARM=${WARM:-300} N=${N:-600} bash ~/sppj/perf-bian-bench.sh | grep "BENCH mode"
done
