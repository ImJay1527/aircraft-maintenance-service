#!/usr/bin/env bash
# Inspect and reprocess messages in RabbitMQ Dead Letter Queues (WP2/WP3 runbook).
#
# Supported queues:
#   saga.sfo.t3.dlq     (default — failed SFO Saga Step T3 commands)
#   aircraft.events.dlq (failed broadcast events from flight.# / aircraft.#)
#
# Usage:
#   ./scripts/reprocess-dlq.sh inspect [queue] [count]
#   ./scripts/reprocess-dlq.sh replay  [queue] [count]
#   DRY_RUN=1 ./scripts/reprocess-dlq.sh replay saga.sfo.t3.dlq 10
#
# In k3s, expose RabbitMQ Management first:
#   kubectl -n aisafe port-forward svc/rabbitmq 15672:15672
#
# Required env vars (loaded from local gitignored .env if present):
#   RABBITMQ_USER=...  RABBITMQ_PASSWORD=...
# Optional env overrides:
#   RABBITMQ_MGMT_URL=http://localhost:15672
#   RABBITMQ_VHOST=%2F   EXCHANGE=aisafe.events
#   OVERRIDE_ROUTING_KEY=<force routing key on replay>
set -euo pipefail

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

ACTION="${1:-inspect}"
QUEUE="${2:-saga.sfo.t3.dlq}"
COUNT="${3:-50}"

MGMT_URL="${RABBITMQ_MGMT_URL:-http://localhost:15672}"
USER="${RABBITMQ_USER:?Set RABBITMQ_USER in .env or environment}"
PASS="${RABBITMQ_PASSWORD:?Set RABBITMQ_PASSWORD in .env or environment}"
VHOST="${RABBITMQ_VHOST:-%2F}"
EXCHANGE="${EXCHANGE:-aisafe.events}"
DRY_RUN="${DRY_RUN:-0}"
OVERRIDE_ROUTING_KEY="${OVERRIDE_ROUTING_KEY:-}"

if ! command -v curl >/dev/null 2>&1 || ! command -v jq >/dev/null 2>&1; then
  echo "ERROR: Both 'curl' and 'jq' are required." >&2
  exit 1
fi

case "$ACTION" in
  inspect)
    echo ">> Inspecting up to $COUNT message(s) in DLQ '$QUEUE' (non-destructive peek)..."
    RESP=$(curl -fsS -u "$USER:$PASS" -H "content-type: application/json" \
      -X POST "$MGMT_URL/api/queues/$VHOST/$QUEUE/get" \
      -d "{\"count\":$COUNT,\"ackmode\":\"ack_requeue_true\",\"encoding\":\"auto\"}")

    TOTAL=$(echo "$RESP" | jq 'length')
    echo "Found $TOTAL message(s) in $QUEUE."
    if [[ "$TOTAL" -eq 0 ]]; then
      exit 0
    fi

    echo "$RESP" | jq -r 'to_entries[] | "
[\(.key + 1)] message_id=\(.value.properties.message_id // "-") correlation_id=\(.value.properties.correlation_id // "-")
    original_exchange=\(.value.properties.headers["x-death"][0].exchange // .value.exchange // "-")
    original_routing_key=\(.value.properties.headers["x-death"][0]["routing-keys"][0] // .value.routing_key // "-")
    death_reason=\(.value.properties.headers["x-death"][0].reason // "unknown") count=\(.value.properties.headers["x-death"][0].count // 1)
    traceparent=\(.value.properties.headers.traceparent // "-")
    payload=\(.value.payload)"'
    ;;

  replay)
    ACKMODE="ack_requeue_false"
    if [[ "$DRY_RUN" == "1" ]]; then
      ACKMODE="ack_requeue_true"
      echo ">> DRY_RUN=1: previewing replay of up to $COUNT message(s) from '$QUEUE'..."
    else
      echo ">> Replaying up to $COUNT message(s) from DLQ '$QUEUE' back to exchange '$EXCHANGE'..."
    fi

    RESP=$(curl -fsS -u "$USER:$PASS" -H "content-type: application/json" \
      -X POST "$MGMT_URL/api/queues/$VHOST/$QUEUE/get" \
      -d "{\"count\":$COUNT,\"ackmode\":\"$ACKMODE\",\"encoding\":\"auto\"}")

    TOTAL=$(echo "$RESP" | jq 'length')
    echo "Retrieved $TOTAL message(s) from $QUEUE."
    if [[ "$TOTAL" -eq 0 ]]; then
      exit 0
    fi

    REPLAYED=0
    while IFS= read -r MSG; do
      ORIG_RK=$(echo "$MSG" | jq -r '.properties.headers["x-death"][0]["routing-keys"][0] // empty')
      RK="${OVERRIDE_ROUTING_KEY:-$ORIG_RK}"
      if [[ -z "$RK" ]]; then
        if [[ "$QUEUE" == "saga.sfo.t3.dlq" ]]; then
          RK="saga.sfo.t3.command"
        else
          RK="aircraft.status.changed"
        fi
      fi

      PUB_BODY=$(echo "$MSG" | jq -c --arg rk "$RK" '{
        properties: (
          (.properties // {})
          | .delivery_mode = 2
          | .headers = ((.headers // {}) | del(."x-death", ."x-first-death-exchange", ."x-first-death-queue", ."x-first-death-reason", ."x-last-death-exchange", ."x-last-death-queue", ."x-last-death-reason") + {"x-dlq-reprocessed": true})
        ),
        routing_key: $rk,
        payload: .payload,
        payload_encoding: (.payload_encoding // "string")
      }')

      MSG_ID=$(echo "$MSG" | jq -r '.properties.message_id // "-"')
      if [[ "$DRY_RUN" == "1" ]]; then
        echo "  [DRY-RUN] would publish message_id=$MSG_ID -> exchange=$EXCHANGE routing_key=$RK"
      else
        OUT=$(curl -fsS -u "$USER:$PASS" -H "content-type: application/json" \
          -X POST "$MGMT_URL/api/exchanges/$VHOST/$EXCHANGE/publish" \
          -d "$PUB_BODY")
        ROUTED=$(echo "$OUT" | jq -r '.routed')
        echo "  [REPLAYED] message_id=$MSG_ID -> exchange=$EXCHANGE routing_key=$RK routed=$ROUTED"
      fi
      REPLAYED=$((REPLAYED + 1))
    done < <(echo "$RESP" | jq -c '.[]')

    echo "Done ($REPLAYED message(s) processed)."
    ;;

  *)
    echo "Usage: $0 {inspect|replay} [queue] [count]" >&2
    exit 1
    ;;
esac
