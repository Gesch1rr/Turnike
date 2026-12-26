#!/usr/bin/env bash
export SIPARIS=${SIPARIS:-5000}
. "$(dirname "$0")/ortak.sh"
OLDURME_ESIGI=$((SIPARIS / 5))

kaos_ac KAOS-08 0 600
odenmis_siparisler_ac tok_no_webhook
app1=$(docker compose ps -q app-1)
ikinci_etkinligi_iptal_et
sql -v etkinlik="$IKINCI_ETKINLIK" -v esik="$OLDURME_ESIGI" < chaos/iptali-bekle.sql
docker kill -s SIGKILL "$app1" > /dev/null
adet=$(sql <<< "SELECT count(*) FROM orders WHERE event_id = '$IKINCI_ETKINLIK' AND status IN ('REFUND_PENDING', 'REFUNDED')")
en_cok "app-1 öldürülünce iptal edilmiş sipariş" "$adet" $((SIPARIS - 1))
not_al "app-1 yaklaşık $adet sipariş iptal edilince öldürüldü"
sleep 30
dc up -d app-1
sleep 10
dc kill -s SIGKILL app-2
sleep 30
dc up -d app-2
saglik_bekle 8081
saglik_bekle 8082
denetle 600
iptal_sonucunu_denetle
not_al "iptalden son iadeye $(sql <<< "SELECT round(extract(epoch FROM max(r.updated_at) - max(e.cancelled_at)), 1)
  FROM refund r JOIN orders o ON o.id = r.order_id JOIN event e ON e.id = o.event_id") saniye"
