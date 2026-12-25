#!/bin/sh
set -eu
umask 077
export DATABASE_URL="postgres://youpu:$(cat /run/secrets/db)@db/youpu_campus"
case "$1" in
  api)
    export YOUPU_PUBLIC_DIR=/run/pair
    export YOUPU_MARKET_KEY="$(cat /run/secrets/payload)"
    export YOUPU_MARKET_RELAYS="{\"hitwh\":\"postgres://market_app:$(cat /run/secrets/relay)@relay/market_hitwh\"}"
    export DISPLAY=:99
    Xvfb :99 -screen 0 2520x1680x24 -nolisten tcp &
    exec youpu-demo ;;
  admin) shift; exec youpu-admin "$@" ;;
  schedule)
    # Explicit opt-in. Recheck source permissions and due dates in Rust.
    while :; do
      hour=$(TZ=Asia/Shanghai date +%H%M)
      if [ "$hour" -ge 800 ]; then
        for channel in disclosure startup internship job fair lecture abroad notice; do
          campus "$channel" || echo "campus $channel failed" >&2
        done
      fi
      if [ "$hour" -ge 830 ]; then ai_daily || echo "daily failed" >&2; fi
      sleep 900
    done ;;
  *) exec "$@" ;;
esac
