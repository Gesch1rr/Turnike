#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"

mesaj_sayisi() {
  docker compose exec -T rabbitmq rabbitmqctl -q list_queues name messages \
    | tr -d '\r' | awk -v ad="$1" '$1 == ad { n = $2 } END { print n + 0 }'
}

dlq_tasi() {
  local kuyruk=$1 zorunlu=${2:-} bas=$SECONDS adet kalan
  adet=$(mesaj_sayisi "$kuyruk.dlq")
  [ "$zorunlu" != zorunlu ] || en_az "$kuyruk.dlq içindeki mesaj" "$adet" 1
  if [ "$adet" = 0 ]; then
    not_al "$kuyruk.dlq içinden 0 mesaj taşındı"
    return 0
  fi
  dc exec -T rabbitmq rabbitmqctl set_parameter shovel "tasi-$kuyruk" "{\"src-uri\":\"amqp://\",\"src-queue\":\"$kuyruk.dlq\",
    \"dest-uri\":\"amqp://\",\"dest-queue\":\"$kuyruk\",\"src-delete-after\":\"queue-length\",\"ack-mode\":\"on-confirm\"}"
  until [ "$(mesaj_sayisi "$kuyruk.dlq")" = 0 ] || [ $((SECONDS - bas)) -ge 60 ]; do sleep 1; done
  kalan=$(mesaj_sayisi "$kuyruk.dlq")
  if [ "$kalan" = 0 ]; then
    not_al "$kuyruk.dlq içinden $adet mesaj taşındı"
  else
    hata "$kuyruk.dlq taşıması 60 saniyede bitmedi, kalan mesaj: $kalan"
  fi
}

kaos_ac KAOS-09 180 120
yuk_baslat
an 60 "e-posta sunucusu durduruluyor"
kesinti=$(db_saati)
dc stop mailpit
an 120 "e-posta sunucusu açılıyor"
en_az "e-posta sunucusu yokken alınan ödeme" "$(pencerede_odenen "$kesinti" "$(db_saati)")" "$(pencere_alt_siniri 60 120)"
dc start --wait mailpit
yuk_bekle
esit "503 BUSY" "$(k6_degeri 'cevap{kod:503_BUSY}' count)" 0
dlq_tasi notification.order-paid zorunlu
dlq_tasi notification.payment-refunded
denetle 120
posta_denetle en_az
