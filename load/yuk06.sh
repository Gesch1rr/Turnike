#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export SURE_SN=${SURE_SN:-1800} SABIT_HIZ=${SABIT_HIZ:-15} ETKINLIK_SN=${ETKINLIK_SN:-60} KOLTUK=${KOLTUK:-2000}
DILIM_SN=$((SURE_SN / 6))
OLCUM_ARASI_SN=${OLCUM_ARASI_SN:-30}
export DILIMLER=ilk:0-$DILIM_SN,son:$((SURE_SN - DILIM_SN))-$SURE_SN

kaynaklari_yaz() {
  local heap baglanti
  heap=$(toplam_olcum jvm.memory.used area:heap)
  baglanti=$(toplam_olcum hikaricp.connections.active)
  sayi_mi "$heap" && sayi_mi "$baglanti" && echo "$((SECONDS - YUK_BASI)) $heap $baglanti" >> "$GUNLUK/kaynak.txt" || true
}

dilim_ortalamasi() {
  awk -v bas="$1" -v son="$2" '$1 >= bas && $1 <= son { heap += $2; baglanti += $3; adet++ }
    END { if (adet) printf "heap %d MB, bağlantı %.1f", heap / adet / 1048576, baglanti / adet }' "$GUNLUK/kaynak.txt"
}

senaryo YUK-06 $((SURE_SN + 200))
ortam_ac "$KISA_SURELER" $((SURE_SN * SABIT_HIZ + SABIT_HIZ))
k6_baslat load/yuk06.js
YUK_BASI=$SECONDS
arka_planda tekrarla "$OLCUM_ARASI_SN" ara_denetim
arka_planda tekrarla "$OLCUM_ARASI_SN" kaynaklari_yaz
k6_bekle
esikleri_denetle
ara_denetimleri_oku "$OLCUM_ARASI_SN"
denetle 300
posta_denetle tam

for ((i = 0; i < 30; i++)); do
  etkin=$(toplam_olcum hikaricp.connections.active)
  [ "$etkin" != 0 ] || break
  sleep 1
done
esit "yük bitince etkin bağlantı" "$etkin" 0

not_al "ilk $DILIM_SN sn: $(dilim_ortalamasi 0 "$DILIM_SN"), p95 $(k6_degeri 'http_req_duration{dilim:ilk}' 'p(95)') ms"
not_al "son $DILIM_SN sn: $(dilim_ortalamasi $((SURE_SN - DILIM_SN)) "$SURE_SN"), \
p95 $(k6_degeri 'http_req_duration{dilim:son}' 'p(95)') ms"
