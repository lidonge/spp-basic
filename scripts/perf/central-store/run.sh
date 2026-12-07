#!/bin/bash
# Central quantum store benchmark (docs/perf/central-quantum-store-2026-12-06.md).
#   run.sh build                       compile the harness; generate + compile CardDemo from $CARDDEMO_SPP
#   run.sh sweep <impl> <tag> [edition] impl = floor | spi | gen; results/<tag>.tsv, one BENCH line per point
# env: BASIC (repo root, built with mvn install), M2 (maven repo), WORK (output dir), CARDDEMO_SPP (carddemo2spp/spp),
#      PG_URL / PG_USER / PG_PASS / PG_CONTAINER (docker container whose synchronous_commit is toggled),
#      DBS="h2 pgr pgd" (pgr = synchronous_commit off, pgd = on), LEGS, DISTS, CALLERS, WARM, SECS, CLIENT_CPUS,
#      EXTRA_CP (e.g. a closed edition's classes for impl=spi edition=pro)
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
BASIC=${BASIC:-$(cd "$HERE/../../.." && pwd)}
M2=${M2:-$HOME/.m2/repository}
WORK=${WORK:-$PWD/cqs-work}
mkdir -p "$WORK/results"
DEPS=$BASIC/appframe/target/classes:$BASIC/sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar
for j in com/h2database/h2/2.2.224/h2-2.2.224.jar org/postgresql/postgresql/42.7.3/postgresql-42.7.3.jar \
         com/zaxxer/HikariCP/5.1.0/HikariCP-5.1.0.jar jakarta/annotation/jakarta.annotation-api/2.1.1/jakarta.annotation-api-2.1.1.jar \
         jakarta/validation/jakarta.validation-api/3.0.2/jakarta.validation-api-3.0.2.jar \
         io/swagger/core/v3/swagger-annotations/2.2.17/swagger-annotations-2.2.17.jar \
         org/openapitools/jackson-databind-nullable/0.2.6/jackson-databind-nullable-0.2.6.jar org/mybatis/mybatis/3.5.15/mybatis-3.5.15.jar; do DEPS="$DEPS:$M2/$j"; done
CP="$WORK/bench:$WORK/gen-h2/classes:$DEPS${EXTRA_CP:+:$EXTRA_CP}"

case "$1" in
build)
  CLI=$BASIC/sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar
  for db in h2 pg; do
    src="$WORK/cd-src-$db"; rm -rf "$src" "$WORK/gen-$db"; cp -r "$CARDDEMO_SPP" "$src"
    # PHY decides the database: the PG copy only rewrites the three resources' connection lines.
    [ $db = pg ] && sed -i -e "s#\"jdbc:h2:mem:carddemo[^\"]*\"#\"${PG_URL:-jdbc:postgresql://127.0.0.1:5432/cqsgen}\"; config username = \"${PG_USER:-cqs}\"; config password = \"${PG_PASS:-cqs}\"#" \
        -e "s#org.h2.Driver#org.postgresql.Driver#" "$src"/carddemo.phy
    java -jar "$CLI" generate --source "$src" --output "$WORK/gen-$db" --package demo.carddemo --environment testing
  done
  mkdir -p "$WORK/gen-h2/classes" "$WORK/bench"
  # the in-process runtime only: leave out the generated Spring web layer (controllers, OpenAPI configuration)
  javac -nowarn -cp "$DEPS" -d "$WORK/gen-h2/classes" $(grep -rL org.springframework "$WORK/gen-h2/src/main/java" --include=*.java)
  javac -nowarn -cp "$WORK/gen-h2/classes:$DEPS" -d "$WORK/bench" "$HERE"/*.java ;;
sweep)
  impl=$2; tag=$3; edition=${4:-standard}; out=$WORK/results/$tag.tsv
  echo "# $(date -Is) $impl $edition $(uptime)" >> "$out"
  for db in ${DBS:-h2 pgr pgd}; do
    res=""
    case $db in
      h2) url="jdbc:h2:mem:$([ $impl = gen ] && echo carddemo || echo floor);DB_CLOSE_DELAY=-1"; extra=""; res=$WORK/gen-h2/src/main/resources;;
      pgr|pgd) [ $db = pgd ] && sc=on || sc=off
          docker exec "${PG_CONTAINER:-cqs-pg16}" psql -U "${PG_USER:-cqs}" -qc "alter system set synchronous_commit=$sc" -c "select pg_reload_conf()" >/dev/null
          base=${PG_URL:-jdbc:postgresql://127.0.0.1:5432/cqsgen}; url=$([ $impl = gen ] && echo "$base" || echo "${base%/*}/cqs")
          extra="user=${PG_USER:-cqs} pass=${PG_PASS:-cqs}"; res=$WORK/gen-pg/src/main/resources;;
    esac
    for legs in ${LEGS:-2 4 6}; do for dist in ${DISTS:-hot spread}; do
      echo "# db=$db legs=$legs dist=$dist $(uptime)" >> "$out"
      taskset -c ${CLIENT_CPUS:-32-39,96-103} java -Xmx8g -cp "$CP:$res" cqs.Bench impl=$impl edition=$edition url="$url" $extra \
          legs=$legs dist=$dist callers=${CALLERS:-1,2,4,8,16,32,64} warm=${WARM:-8} secs=${SECS:-6} 2>&1 \
        | grep -E "^BENCH|FIRST_ERROR|CAUSE" | sed "s/^BENCH/BENCH\t$db/" >> "$out"
    done; done
  done
  echo "# done $(date -Is)" >> "$out" ;;
*) sed -n 2,9p "$0"; exit 2 ;;
esac
