#!/usr/bin/env bash
# Watch one device's live DB for a marker string; prints the first-seen time.
# Usage:  bash watch-db.sh <adb-serial> <marker> [timeout-seconds]
# Resolution ~1s (each poll = run-as + strings over db+wal on the device).
set -u
SERIAL=${1:?serial}
MARKER=${2:?marker}
LIMIT=${3:-120}
adb -s "$SERIAL" shell "start=\$(date +%s); while [ \$((\$(date +%s)-start)) -lt $LIMIT ]; do \
if run-as dev.quire.compose sh -c 'strings files/Quire/quire.db files/Quire/quire.db-wal 2>/dev/null | grep -q $MARKER'; then \
echo \"HIT \$(date +%s) \$(date +%T.%N)\"; exit 0; fi; sleep 0.35; done; echo MISS_$LIMIT \$(date +%T)"; echo "exit=$?"
