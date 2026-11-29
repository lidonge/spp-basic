bash ~/sppj/perf-opexbase.sh > ~/sppj/perf-opexbase.log 2>&1
for i in 1 2; do
  echo -n "opex before: "; M2=$HOME/sppj/m2/basic-perf-opex-base CPUS=44-47 OPEX_WARM=300 OPEX_N=1000 bash ~/sppj/perf-opex-bench.sh | grep "BENCH opex"
  echo -n "opex after:  "; CPUS=44-47 OPEX_WARM=300 OPEX_N=1000 bash ~/sppj/perf-opex-bench.sh | grep "BENCH opex"
done
for i in 1 2; do
  echo -n "opex after long-warm: "; CPUS=44-47 OPEX_WARM=1500 OPEX_N=4000 bash ~/sppj/perf-opex-bench.sh | grep "BENCH opex"
  echo -n "bian after long-warm: "; CPUS=44-47 WARM=1500 N=1500 bash ~/sppj/perf-bian-bench.sh | grep "BENCH mode"
done
