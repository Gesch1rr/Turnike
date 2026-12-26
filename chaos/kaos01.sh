#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"

oldur_ve_ac() {
  local servis=$1 port=$2 oldurme=$3 acma=$4 bas
  an "$oldurme" "$servis öldürülüyor"
  bas=$(db_saati)
  dc kill -s SIGKILL "$servis"
  an "$acma" "$servis açılıyor"
  en_az "$servis kapalıyken alınan ödeme" "$(pencerede_odenen "$bas" "$(db_saati)")" "$(pencere_alt_siniri "$oldurme" "$acma")"
  dc up -d "$servis"
  saglik_bekle "$port"
}

kaos_ac KAOS-01 180 180
yuk_baslat
oldur_ve_ac app-1 8081 60 90
oldur_ve_ac app-2 8082 120 150
yuk_bekle
denetle 180
not_al "yinelenen istek $(k6_degeri baglanti_hatasi count), farklı deneme $(k6_degeri farkli_deneme count)"
