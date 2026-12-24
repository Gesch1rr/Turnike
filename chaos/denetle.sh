#!/usr/bin/env bash
set -euo pipefail
sql() { docker compose exec -T postgres psql -U bilet -d bilet -qAt "$@"; }
kalan() {
  local db mq
  db=$(sql < chaos/kalan.sql)
  mq=$(docker compose exec -T rabbitmq rabbitmqctl -q list_queues messages | awk '{s += $1} END {print s + 0}')
  echo $((db + mq))
}
for ((i = 0; i < ${1:-180}; i++)); do
  n=$(kalan); [ "$n" = 0 ] && break; sleep 1
done
[ "$n" = 0 ] || { echo "durulmadı, kalan iş: $n"; exit 1; }
ihlal=$(sql -v now="now()" < app/src/test/resources/invariants.sql)
[ -z "$ihlal" ] || { echo "$ihlal"; exit 1; }
paid=$(sql <<< "SELECT coalesce(sum(total_minor), 0) FROM orders WHERE status = 'PAID'")
psp=$(curl -fs localhost:8090/psp/v1/test/balance | jq '.capturedMinor - .refundedMinor')
[ "$paid" = "$psp" ] || { echo "kasa farkı: PAID=$paid PSP=$psp"; exit 1; }
echo "tamam, $i saniyede duruldu, PAID toplamı $paid kuruş"
