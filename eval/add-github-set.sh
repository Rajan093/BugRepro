#!/usr/bin/env bash
# Builds the GitHub recent set (jsoup bugs closed in 2025-2026, after the local model's training data).
# Selection rule: closed issues labelled "bug" whose closing commit is linked on the issue; every such issue
# listed below is attempted, and only entries whose fix tests fail-before/pass-after are kept.
set -uo pipefail
cd "$(dirname "$0")/.."
while read -r issue commit; do
  if grep -q "\"jsoup-$issue\"" eval/datasets/github.json 2>/dev/null; then echo "jsoup-$issue: already added"; continue; fi
  # </dev/null: docker compose run would otherwise read (and swallow) the rest of this list from stdin.
  ./bugrepro dataset add --repo https://github.com/jhy/jsoup --issue "$issue" --fix-commit "$commit" </dev/null
done <<'LIST'
2638 659b7d27d32a9bbe082bcc19224693bc1e957b4d
2628 12390349fab508968ca1a7309f3149d7e9f09029
2631 81718491972c21a911c5964b2cae06fdc201dfb3
2629 093e2f58492c531667e551e8793513a41b22443e
2627 f79f21d251453fcf9efc1fe98ca6878e25df5bfc
2619 b523b7aa713c70dcbbde1ce58ac2a60966a4d892
2594 444c5a5d9ebf958aa5e834841455bf74384b9297
2578 f10c02e12a15ca3d5acf17e732812172acd819ce
2573 aff65074ac3f23af16997ab05a1e664df97b913a
2571 598a895abe717a18d9f8b2df27d8c19799e7ae64
2503 fbdd177b33a043a97ff76c998ef103439d9debf8
2476 7c32b7e105184ee2e2027b2dd25bec8dac85f934
2475 03f9ed13391005583b5cb760ca55657a4a5ae51f
2397 de2bfde155891ecbba3ad6065f2145bca6b29e4a
2395 2d7bd24eb3c48dd63d6eb06796a5f51f5c8436a9
LIST
