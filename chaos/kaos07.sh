#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export BAGLANTI_YENILE=evet YARIM_KALAN_YASAK=evet
KAPANMA_SINIRI_SN=20
K6=(docker compose run --rm -T k6)

yeniden_baslat() {
  local servis=$1 port=$2 bas=$SECONDS kod
  dc stop "$servis"
  en_cok "$servis kapanma süresi" $((SECONDS - bas)) "$KAPANMA_SINIRI_SN"
  kod=$(docker inspect -f '{{.State.ExitCode}}' "$(docker compose ps -aq "$servis")")
  [ "$kod" != 137 ] || hata "$servis 137 koduyla öldürüldü"
  not_al "$servis $((SECONDS - bas)) saniyede kapandı, çıkış kodu $kod"
  dc up -d "$servis"
  saglik_bekle "$port"
}

kaos_ac KAOS-07 180 120
yuk_baslat
an 60 "örnekler sırayla yeniden başlatılıyor"
yeniden_baslat app-1 8081
yeniden_baslat app-2 8082
yuk_bekle
denetle 120
not_al "yarım kalan istek $(k6_degeri yarim_kalan count), diğer örneğe yinelenen $(k6_degeri baglanti_hatasi count)"
