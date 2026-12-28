#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")" && pwd)
server_home=${FIESTA_SERVER_HOME:-/home/ubuntu/fiesta}
paper_api="$server_home/libraries/io/papermc/paper/paper-api/1.21.11-R0.1-SNAPSHOT/paper-api-1.21.11-R0.1-SNAPSHOT.jar"

if [[ ! -f "$paper_api" || ! -d "$server_home/libraries" ]]; then
  echo 'Set FIESTA_SERVER_HOME to a Paper 1.21.11 server with its libraries directory.' >&2
  exit 2
fi

libraries=$(find "$server_home/libraries" -type f -name '*.jar' -print | paste -sd: -)
classpath="$paper_api:$libraries"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$root/dist"
find "$root/src/main/java" -type f -name '*.java' -print > "$work/sources.txt"
javac --release 21 -proc:none -encoding UTF-8 -cp "$classpath" -d "$work/classes" @"$work/sources.txt"
cp "$root/plugin.yml" "$root/config.yml" "$work/classes/"
jar --create --file "$root/dist/FiestaAutoChopper.jar" -C "$work/classes" .
sha256sum "$root/dist/FiestaAutoChopper.jar"
