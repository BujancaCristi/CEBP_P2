#!/usr/bin/env bash
# Rebuild the insights database from Kafka offset 0.
# Usage (from repo root or s2-insights/): ./s2-insights/scripts/replay.sh
# Env: COMPOSE_FILE (optional), PG_SERVICE (default insights-db),
#      KAFKA_SERVICE (default kafka), S2_SERVICE (default s2-insights)
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
COMPOSE=(docker compose -f "${COMPOSE_FILE:-$REPO_ROOT/docker-compose.yml}")

KAFKA_SERVICE=${KAFKA_SERVICE:-kafka}
PG_SERVICE=${PG_SERVICE:-insights-db}
S2_SERVICE=${S2_SERVICE:-s2-insights}
DB_USER=${S2_DB_USER:-insights}
DB_NAME=${S2_DB_NAME:-insights}

echo "1/4 stopping $S2_SERVICE (the consumer group must be inactive to reset offsets)"
"${COMPOSE[@]}" stop "$S2_SERVICE" >/dev/null

echo "2/4 truncating the read model"
"${COMPOSE[@]}" exec -T "$PG_SERVICE" psql -U "$DB_USER" -d "$DB_NAME" -c \
  "TRUNCATE processed_events, trades_view, daily_stock_stats, bot_daily_stats, incidents_view, bot_configs_view;"

echo "3/4 resetting consumer group s2-insights to the earliest offset"
"${COMPOSE[@]}" exec -T "$KAFKA_SERVICE" /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --group s2-insights --reset-offsets --to-earliest --all-topics --execute

echo "4/4 starting $S2_SERVICE"
"${COMPOSE[@]}" start "$S2_SERVICE" >/dev/null
echo "done - watch GET /api/stats/daily converge to the same numbers as before"
