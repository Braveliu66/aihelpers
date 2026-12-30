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
    next_daily=0
    while :; do
      hour=$(TZ=Asia/Shanghai date +%H%M)
      if [ "$hour" -ge 800 ] && [ "$hour" -le 2000 ]; then
        campus --all || echo "campus failed" >&2
      fi
      if [ "$hour" -ge 830 ] && [ "$(date +%s)" -ge "$next_daily" ]; then
        ai_daily || echo "daily failed" >&2
        next_daily=$(($(date +%s) + 900))
      fi
      sleep $((60 - $(date +%s) % 60))
    done ;;
  *) exec "$@" ;;
esac
