#!/usr/bin/env bash
# Invoke through the workspace build wrapper.
set -euo pipefail

if [[ $# -ne 4 ]]; then
    echo "Usage: $0 CLI_JAR SPP_SOURCE SPPTEST_SOURCE GENERATED_PROJECT" >&2
    exit 2
fi
jar=$1
source=$2
tests=$3
output=$4
scripts=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)

java -jar "$jar" build --target spring-mybatis --environment testing \
    --source "$source" --tests "$tests" --out "$output"
python3 "$scripts/prepare-carddemo.py" "$output/src/test/java/com/servpp/generated/carddemo"

container="spp-carddemo-$RANDOM-$$"
docker run -d --rm --name "$container" -e POSTGRES_HOST_AUTH_METHOD=trust \
    -p 127.0.0.1::5432 postgres:16-alpine
trap 'docker stop "$container" >/dev/null' EXIT
for ((attempt = 0; attempt < 60; attempt++)); do
    if docker exec "$container" pg_isready -h 127.0.0.1 -U postgres >/dev/null 2>&1; then break; fi
    sleep 1
done
docker exec "$container" psql -U postgres -Atc 'show server_version'
export SPRING_DATASOURCE_URL="jdbc:postgresql://$(docker port "$container" 5432/tcp)/postgres"
export SPRING_DATASOURCE_USERNAME=postgres SPRING_SQL_INIT_MODE=always
mvn -B -f "$output/pom.xml" verify
