#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export SUNUCU_HATASI_SERBEST=evet
IYILESME_SINIRI_SN=30

PSP_CAGIRMAYAN_ISLER="HoldExpiryJob OutboxPublisher EventCancelledConsumer"

is_hatalari() {
  local is
  for is in $PSP_CAGIRMAYAN_ISLER; do echo "$is=$(toplam_olcum job.failed "job:$is")"; done | paste -sd' '
}

acilis_zamanlari() { docker inspect -f '{{.State.StartedAt}}' $(docker compose ps -q app-1 app-2); }

kayit_dene() {
  local eposta=iyilesme-$RANDOM-$RANDOM-$SECONDS@test.local
  curl -s -o "$GUNLUK/kayit.json" -m 5 -w '%{http_code}' \
    --json "{\"email\":\"$eposta\",\"password\":\"parola-12345\"}" "http://127.0.0.1:$1/api/v1/auth/register" || true
}

iyilesmeyi_bekle() {
  local bas port
  until docker compose exec -T postgres pg_isready -q -U bilet -d bilet; do sleep 0.2; done
  bas=$SECONDS
  for port in "${ORNEK_PORTLARI[@]}"; do
    until [ "$(kayit_dene "$port")" = 201 ] || [ $((SECONDS - bas)) -gt "$IYILESME_SINIRI_SN" ]; do sleep 0.5; done
  done
  en_cok "$1 sonrası iyileşme süresi" $((SECONDS - bas)) "$IYILESME_SINIRI_SN"
  not_al "$1 sonrası $((SECONDS - bas)) saniyede iki örnek de 201 döndü"
}

kaos_ac KAOS-05 240 240
acilis=$(acilis_zamanlari)
yuk_baslat
an 60 "PostgreSQL yeniden başlatılıyor"
dc restart postgres
iyilesmeyi_bekle "yeniden başlatma"
an 150 "PostgreSQL öldürülüyor"
dc kill -s SIGKILL postgres
dc up -d postgres
iyilesmeyi_bekle "çökme"
sleep 5
is_hatasi=$(is_hatalari)
yuk_bekle
denetle 240
esit "kesinti bittikten sonra job.failed" "$(is_hatalari)" "$is_hatasi"
esit "örneklerin açılış zamanı" "$(acilis_zamanlari)" "$acilis"
not_al "5xx $(k6_degeri sunucu_hatasi count), BUSY $(k6_degeri 'cevap{kod:503_BUSY}' count), $is_hatasi"
