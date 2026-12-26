#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export ISTEK_SINIRI=true KAPI=true
export DILIMLER=normal:0-$(olcekli 60),kapali:$(olcekli 60)-$(olcekli 105),donma:$(olcekli 150)-$(olcekli 180)
TOPARLANMA_SN=${TOPARLANMA_SN:-10}
REDIS_KOMUTU=2
KOMUT_SINIRI_MS=100
OLCUM_PAYI_MS=50

redis_ping_bekle() {
  local bas=$SECONDS
  until [ "$(docker compose exec -T redis redis-cli ping 2> /dev/null | tr -d '\r')" = PONG ]; do
    [ $((SECONDS - bas)) -lt 30 ] || { hata "Redis 30 saniyede PONG dönmedi"; return 1; }
    sleep 0.2
  done
}

redis_bekleme_siniri() {
  awk -v n="$1" -v k="$REDIS_KOMUTU" -v s="$KOMUT_SINIRI_MS" -v p="$OLCUM_PAYI_MS" 'BEGIN { print n + k * s + p }'
}

dilimleri_denetle() {
  local dilim normal kapali donma normal_orta donma_orta
  for dilim in normal kapali donma; do
    en_az "$dilim diliminde rezervasyon sayısı" "$(k6_degeri "cevap{name:rezervasyon,dilim:$dilim}" count)" 1
  done
  normal=$(k6_degeri 'http_req_duration{name:rezervasyon,dilim:normal}' 'p(95)')
  kapali=$(k6_degeri 'http_req_duration{name:rezervasyon,dilim:kapali}' 'p(95)')
  donma=$(k6_degeri 'http_req_duration{name:rezervasyon,dilim:donma}' 'p(95)')
  normal_orta=$(k6_degeri 'http_req_duration{name:rezervasyon,dilim:normal}' med)
  donma_orta=$(k6_degeri 'http_req_duration{name:rezervasyon,dilim:donma}' med)
  en_cok "Redis kapalıyken rezervasyon p95" "$kapali" "$(redis_bekleme_siniri "$normal")"
  en_cok "Redis donukken ortanca rezervasyon süresi" "$donma_orta" "$(redis_bekleme_siniri "$normal_orta")"
  not_al "rezervasyon p95 normal $normal ms, kapalı $kapali ms, donmada $donma ms"
  not_al "rezervasyon ortanca normal $normal_orta ms, donmada $donma_orta ms"
}

atlama_durmali() {
  local ilk
  sleep "$TOPARLANMA_SN"
  ilk=$(toplam_olcum gate.bypassed)
  an "$1" "$2"
  esit "Redis döndükten $TOPARLANMA_SN sn sonra atlanan kapı" "$(toplam_olcum gate.bypassed)" "$ilk"
}

kaos_ac KAOS-02 240 120
yuk_baslat
an 60 "Redis durduruluyor"
dc stop redis
an 105 "Redis açılıyor"
en_az "Redis yokken atlanan kapı" "$(toplam_olcum gate.bypassed)" 1
en_az "Redis yokken atlanan istek sınırı" "$(toplam_olcum ratelimit.bypassed)" 1
dc start redis
redis_ping_bekle
atlama_durmali 148 "atlama ölçüldü"
once=$(toplam_olcum gate.bypassed)
an 150 "Redis donduruluyor"
dc pause redis
an 180 "Redis çözülüyor"
en_az "donma sırasında atlanan kapı" "$(toplam_olcum gate.bypassed)" "$(bir_fazla "$once")"
dc unpause redis
redis_ping_bekle
atlama_durmali 230 "atlama ölçüldü"
yuk_bekle
denetle 120

dilimleri_denetle
not_al "atlanan kapı $(toplam_olcum gate.bypassed), atlanan sınır $(toplam_olcum ratelimit.bypassed)"
