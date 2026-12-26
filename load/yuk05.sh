#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
export VUS=${VUS:-1000} HAZIRLIK_SN=${HAZIRLIK_SN:-90}
TEKRAR=${TEKRAR:-3}
KIPLER=${KIPLER:-kapi-acik redis-yok kapi-kapali}
PORT=${ORNEK_PORTLARI[0]}
ISTATISTIK_GECIKMESI_SN=11
export BASE_URL=http://127.0.0.1:$PORT

kipe_gec() {
  local kapi=true
  [ "$1" != kapi-kapali ] || kapi=false
  docker compose up -d --wait redis >> "$GUNLUK/compose.log" 2>&1
  KAPI=$kapi docker compose up -d --wait --force-recreate --no-deps app-1 app-2 >> "$GUNLUK/compose.log" 2>&1
  [ "$1" != redis-yok ] || docker compose stop redis >> "$GUNLUK/compose.log" 2>&1
}

transaction_sayisi() {
  sleep "$ISTATISTIK_GECIKMESI_SN"
  sql <<< "SELECT xact_commit + xact_rollback FROM pg_stat_database WHERE datname = 'bilet'"
}

rezervasyon_cevaplari() {
  awk -F, 'NR == 1 { for (i = 1; i <= NF; i++) sutun[$i] = i; next }
    $1 == "http_req_duration" && $sutun["url"] ~ /\/holds$/ { print $sutun["status"], $sutun["metric_value"] }' "$1"
}

durum_sayisi() { awk -v kod="$2" '$1 == kod { adet++ } END { print adet + 0 }' "$1"; }
p95() { awk '{ print $2 }' "$1" | sort -g | awk '{ sure[NR] = $1 } END { print int(sure[int((NR * 95 + 99) / 100)]) }'; }

kosu() {
  local kip=$1 ad=$1-$2 secenek=() bas atlanan atlanan_son islem cevaplar tekrar
  cevaplar=$GUNLUK/$ad.txt
  [ "$kip" = kapi-acik ] || secenek=(--no-thresholds)
  kipe_gec "$kip"
  atlanan=$(olcum "$PORT" gate.bypassed)
  islem=$(transaction_sayisi)
  tekrar=$(tekrar_sonuclari)
  bas=$SECONDS
  k6_kos --summary-mode disabled --out "csv=$GUNLUK/$ad.csv" "${secenek[@]}" load/yuk01.js
  bas=$((SECONDS - bas))
  islem=$(($(transaction_sayisi) - islem))
  atlanan_son=$(olcum "$PORT" gate.bypassed)
  en_az "$ad atlanan kapı başlangıç" "$atlanan" 0
  en_az "$ad atlanan kapı bitiş" "$atlanan_son" 0
  if sayi_mi "$atlanan" && sayi_mi "$atlanan_son"; then
    atlanan=$(awk -v a="$atlanan" -v b="$atlanan_son" 'BEGIN { printf "%.15g\n", b - a }')
  else
    atlanan=0
  fi
  not_al "$ad $(tekrar_ozeti "$tekrar" "$(tekrar_sonuclari)")"
  rezervasyon_cevaplari "$GUNLUK/$ad.csv" > "$cevaplar"

  esit "$ad 201" "$(durum_sayisi "$cevaplar" 201)" 1
  esit "$ad 201, 409 ve 503 toplamı" \
    $(($(durum_sayisi "$cevaplar" 201) + $(durum_sayisi "$cevaplar" 409) + $(durum_sayisi "$cevaplar" 503))) "$VUS"
  [ "$kip" != kapi-acik ] || esit "$ad 409" "$(durum_sayisi "$cevaplar" 409)" $((VUS - 1))
  esit "$ad HELD koltuk ve rezervasyon" "$(sql < load/yuk05-koltuk.sql)" "1|1"
  echo "$kip $islem $(durum_sayisi "$cevaplar" 409) $(durum_sayisi "$cevaplar" 503) $(p95 "$cevaplar") $atlanan $bas" \
    | tee -a "$GUNLUK/tablo.txt" | awk '{ printf "  %-12s transaction %s, 409 %s, BUSY %s, p95 %s ms, atlanan kapı %s, %s sn\n", $1, $2, $3, $4, $5, $6, $7 }'
}

senaryo YUK-05 $((60 + TEKRAR * $(wc -w <<< "$KIPLER") * (HAZIRLIK_SN + 50)))
ortam_ac "$NORMAL_SURELER" 1
read -ra kipler <<< "$KIPLER"
kip_sayisi=${#kipler[@]}
for ((tur = 1; tur <= TEKRAR; tur++)); do
  for ((i = 0; i < kip_sayisi; i++)); do
    kosu "${kipler[$(((i + tur - 1) % kip_sayisi))]}" "$tur"
  done
done
degismezler_denetle "yükten sonra"
while read -r satir; do not_al "$satir"; done < <(awk '
  { adet[$1]++; islem[$1] += $2; busy[$1] += $4; sure[$1] += $5; kapi[$1] += $6 }
  END { for (kip in adet) printf "%s ortalaması: transaction %d, BUSY %d, p95 %d ms, atlanan kapı %d\n",
    kip, islem[kip] / adet[kip], busy[kip] / adet[kip], sure[kip] / adet[kip], kapi[kip] / adet[kip] }' "$GUNLUK/tablo.txt")
