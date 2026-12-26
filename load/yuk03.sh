#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export SURE_SN=${SURE_SN:-360} TEPE_HIZ=${TEPE_HIZ:-40} KOLTUK=${KOLTUK:-20000}

senaryo YUK-03 $((SURE_SN + 200))
ortam_ac "$KISA_SURELER" $((SURE_SN * TEPE_HIZ))
arka_planda tekrarla 1 bekleyen_olay_yaz
k6_kos load/yuk03.js
esikleri_denetle
denetle 300
posta_denetle tam

odenen=$(odenen_siparis_sayisi)
not_al "saniyede $(bol "$odenen" "$SURE_SN") ödenen sipariş"
not_al "ödeme p95 $(k6_degeri 'http_req_duration{name:odeme}' 'p(95)') ms"
not_al "503 ödeme $(k6_degeri 'cevap{kod:503_PAYMENT_UNAVAILABLE}' count)/$(k6_degeri 'cevap{name:odeme}' count)"
not_al "outbox tepe $(en_buyuk "$GUNLUK/outbox.txt")"
