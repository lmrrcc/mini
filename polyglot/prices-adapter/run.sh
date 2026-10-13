#!/bin/sh
set -e
root=$(cd "$(dirname "$0")/../.." && pwd)
"$root/mvnw" -q -B -ntp -f "$root/polyglot/prices-adapter/pom.xml" -DskipTests package 1>&2
exec java -jar "$root/polyglot/prices-adapter/target/prices-adapter.jar" "$@"
