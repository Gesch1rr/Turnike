#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export KULLANICI=${KULLANICI:-2000} KOLTUK=${KOLTUK:-5000} ACILIS_SN=${ACILIS_SN:-60} SURE_SN=${SURE_SN:-60}

senaryo YUK-02B $((ACILIS_SN + SURE_SN + 80))
ortam_ac "$NORMAL_SURELER" "$KULLANICI"
metrik_baslat
k6_kos load/yuk02b.js
metrik_ozetle
esikleri_denetle
degismezler_denetle "yükten sonra"

dolu=$(sql <<< "SELECT count(*) FROM event_seat WHERE status = 'HELD'")
erken=$(sql <<< "SELECT count(*) FROM seat_hold h JOIN event e ON e.id = h.event_id WHERE h.created_at < e.sales_open_at")
esit "HELD koltuk ile 201 alan koltuk" "$dolu" "$(k6_degeri alinan_koltuk count)"
esit "satış açılmadan yazılan rezervasyon" "$erken" 0

toplam=$(k6_degeri 'cevap{name:rezervasyon}' count)
kod_sayisi() { k6_degeri "cevap{name:rezervasyon,kod:$1}" count; }
not_al "ilk 10 saniyede 201: $(sql < load/yuk02-ilk10.sql)"
not_al "409: $(kod_sayisi 409_SEAT_CONTENDED) SEAT_CONTENDED, $(kod_sayisi 409_SEAT_UNAVAILABLE) SEAT_UNAVAILABLE, \
$(kod_sayisi 409_EVENT_NOT_ON_SALE) EVENT_NOT_ON_SALE"
not_al "BUSY %$(bol "$(kod_sayisi 503_BUSY)00" "$toplam") (hedef %1 altı)"
not_al "rezervasyon p95 $(k6_degeri 'http_req_duration{name:rezervasyon}' 'p(95)') ms (hedef 500)"
not_al "$dolu koltuk doldu"
not_al "harita: $(k6_degeri harita_200 count) kez 200, $(k6_degeri harita_304 count) kez 304, p95 $(k6_degeri 'http_req_duration{name:harita}' 'p(95)') ms"
