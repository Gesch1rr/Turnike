#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export APP2_SAAT_FARKI=PT3S SINIRDA_ORANI=0.3
DENETIM_ARASI_SN=10
WEBHOOK=uri:/api/v1/psp/webhooks

kaos_ac KAOS-06 300 180
yuk_baslat
arka_planda tekrarla "$DENETIM_ARASI_SN" ara_denetim
yuk_bekle
ara_denetimleri_oku "$DENETIM_ARASI_SN"
denetle 180

esit "aynı anda iki siparişe bağlı koltuk" "$(sql < chaos/cakisan-siparis.sql)" 0
esit "imzası reddedilen webhook" "$(olcum 8082 http.server.requests "$WEBHOOK&tag=status:401")" 0
en_az "kabul edilen webhook" "$(olcum 8082 http.server.requests "$WEBHOOK&tag=status:200")" 1
not_al "süre sınırında $(k6_degeri 'cevap{kod:409_HOLD_EXPIRED}' count) HOLD_EXPIRED"
not_al "$(wc -l < "$GUNLUK/siparis.txt") sipariş açıldı"
