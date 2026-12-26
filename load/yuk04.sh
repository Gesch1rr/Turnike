#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export SURE_SN=${SURE_SN:-120} OKUMA_HIZI=${OKUMA_HIZI:-300} REZERVASYON_HIZI=${REZERVASYON_HIZI:-20} KOLTUK=${KOLTUK:-5000}
HAZIRLIK_OKUMASI=1

senaryo YUK-04 $((SURE_SN + 80))
ortam_ac "$NORMAL_SURELER" $((SURE_SN * REZERVASYON_HIZI + SURE_SN + 100))
sql <<< "SELECT pg_stat_statements_reset()" > /dev/null
k6_kos load/yuk04.js
esikleri_denetle
degismezler_denetle "yükten sonra"

sorgu=$(sql <<< "SELECT coalesce(sum(calls), 0) FROM pg_stat_statements WHERE query LIKE '%AS available%FROM event_seat%'")
en_az "harita sorgusu" "$sorgu" 1
en_cok "harita sorgusu" "$sorgu" $((${#ORNEK_PORTLARI[@]} * (SURE_SN + 1) + HAZIRLIK_OKUMASI))

not_al "$(k6_degeri 'cevap{name:harita}' count) okuma, $sorgu harita sorgusu"
not_al "okuma p95 $(k6_degeri 'http_req_duration{name:harita}' 'p(95)') ms"
not_al "açılmış cevap $(k6_degeri cevap_bayti med) bayt, ağdan gelen $(k6_degeri data_received count) bayt, saniyede $(bol "$(k6_degeri data_received rate)" 1048576) MB"
not_al "koltuk haritaya en geç $(k6_degeri yansima max) ms sonra yansıdı"
not_al "başlatılamayan istek $(k6_degeri dropped_iterations count)"
