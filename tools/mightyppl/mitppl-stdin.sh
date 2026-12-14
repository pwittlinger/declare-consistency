#!/usr/bin/env bash
# Reads an MITL formula from standard input and checks it with MightyPPL on finite timed words.
# Entry point of the Docker image (the checker's {stdin} mode).
set -euo pipefail
spec=$(mktemp --suffix=.mitl)
trap 'rm -f "$spec"' EXIT
cat > "$spec"
exec mitppl "$spec" --fin "$@"
