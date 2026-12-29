#!/bin/sh
set -eu
umask 077
db=$(cat /run/secrets/database)
relay=$(cat /run/secrets/relay)
task=$(cat /run/secrets/task)
payload=$(cat /run/secrets/payload)
test -n "$db" && test -n "$relay" && test -n "$payload" && test "${#task}" = 64 || exit 1
export DATABASE_URL="postgres://postgres:$db@db/$CAMPUS_DB"
export YOUPU_TASK_KEY="$task" YOUPU_MARKET_KEY="$payload"
export YOUPU_MARKET_RELAYS="{\"hitwh\":\"postgres://market_app:$relay@relay/market_hitwh\"}"
export DISPLAY=:99
Xvfb :99 -screen 0 2520x1680x24 -nolisten tcp &
exec youpu-demo
