# Source this before changing directory so relative overrides work in child scripts.
BENCH_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd) || exit 1
: "${PERFCS_HOME:=$(cd "$BENCH_DIR/../../.." && pwd)/target/perfcs}"
[[ $PERFCS_HOME = /* ]] || PERFCS_HOME=$PWD/$PERFCS_HOME
export PERFCS_HOME

load_bench_env() {
  if [[ -f "$PERFCS_HOME/perfcs-env.sh" ]]; then
    . "$PERFCS_HOME/perfcs-env.sh" || exit 1
  fi
  : "${M2:?Set M2 to the local Maven repository}"
}
