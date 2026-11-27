#!/usr/bin/env sh
# SOSync - build and run on macOS / Linux / Git Bash. Needs Java 21 or newer.
set -e
cd "$(dirname "$0")"
rm -rf out
javac -encoding UTF-8 -d out -sourcepath src src/sosync/Main.java
[ -f web/icons/icon-192.png ] || java tools/IconGen.java web/icons
exec java -cp out sosync.Main
