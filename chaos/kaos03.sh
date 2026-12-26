#!/usr/bin/env bash
export SIPARIS=${SIPARIS:-50}
. "$(dirname "$0")/ortak.sh"
BOSALMA_SINIRI_SN=60

kaos_ac KAOS-03 240 180
odenmis_siparisler_ac tok_ok
arka_planda tekrarla 1 bekleyen_olay_yaz
yuk_baslat
an 60 "RabbitMQ durduruluyor"
kesinti=$(db_saati)
dc stop rabbitmq
an 90 "ikinci etkinlik iptal ediliyor"
ikinci_etkinligi_iptal_et
an 180 "RabbitMQ açılıyor"
en_az "broker yokken alınan ödeme" "$(pencerede_odenen "$kesinti" "$(db_saati)")" "$(pencere_alt_siniri 60 180)"
en_az "broker yokken bekleyen olay" "$(olcum 8081 outbox.pending)" 1
dc start --wait rabbitmq
bas=$SECONDS
until [ "$(olcum 8081 outbox.pending)" = 0 ] || [ $((SECONDS - bas)) -gt "$BOSALMA_SINIRI_SN" ]; do sleep 0.3; done
en_cok "outbox boşalma süresi" $((SECONDS - bas)) "$BOSALMA_SINIRI_SN"
not_al "outbox tepe $(en_buyuk "$GUNLUK/outbox.txt"), $((SECONDS - bas)) saniyede boşaldı"
yuk_bekle
denetle 180
iptal_sonucunu_denetle
posta_denetle tam
