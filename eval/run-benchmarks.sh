#!/usr/bin/env bash
# Reproduces every number in the README. Resumable: finished bugs are skipped (use --force to redo).
set -uo pipefail
cd "$(dirname "$0")/.."
for mode in single agent; do
  ./bugrepro eval --set defects4j --project Csv --mode "$mode" "$@"
  ./bugrepro eval --set defects4j --project Cli --limit 10 --mode "$mode" "$@"
done
./bugrepro eval retrieval --project Csv "$@"
./bugrepro eval retrieval --project Cli --limit 10 "$@"
./bugrepro eval --set github --mode single "$@"
./bugrepro eval --set github --mode agent "$@"
./bugrepro eval table > eval/RESULTS.md
echo "done: eval/RESULTS.md"
