olcum() {
  local cikti kod govde deger
  cikti=$(curl -s -m 5 -w '\n%{http_code}' -H "Authorization: Bearer $ADMIN_TOKEN" \
    "http://127.0.0.1:$1/actuator/metrics/$2${3:+?tag=$3}" 2> /dev/null) \
    || { echo "OLCUM_HATASI(baglanti:$1)"; return 0; }
  kod=${cikti##*$'\n'}
  kod=${kod//$'\r'/}
  govde=${cikti%$'\n'*}
  if [ "$kod" = 404 ]; then
    echo 0
    return 0
  fi
  if [ "$kod" != 200 ]; then
    echo "OLCUM_HATASI(http_$kod:$1)"
    return 0
  fi
  deger=$(jq -er '.measurements[0].value | select(type == "number")' <<< "$govde" 2> /dev/null) \
    || { echo "OLCUM_HATASI(bozuk:$1)"; return 0; }
  deger=${deger//$'\r'/}
  sayi_mi "$deger" || { echo "OLCUM_HATASI(bozuk:$1)"; return 0; }
  awk -v d="$deger" 'BEGIN { printf "%.15g\n", d + 0 }'
}

toplam_olcum() {
  local toplam=0 port deger
  for port in "${ORNEK_PORTLARI[@]}"; do
    deger=$(olcum "$port" "$@")
    sayi_mi "$deger" || { echo "$deger"; return 0; }
    toplam=$(awk -v a="$toplam" -v b="$deger" 'BEGIN { printf "%.15g\n", a + b }')
  done
  echo "$toplam"
}

degismezler_denetle() {
  local ihlal
  ihlal=$(sql -v now="now()" < app/src/test/resources/invariants.sql)
  [ -z "$ihlal" ] || hata "değişmez kural ihlali ($1): $(head -3 <<< "$ihlal")"
}

odenen_siparis_sayisi() {
  if [ -n "${IKINCI_ETKINLIK:-}" ]; then
    sql <<< "SELECT count(*) FROM orders WHERE paid_attempt_id IS NOT NULL AND event_id <> '$IKINCI_ETKINLIK'"
  else
    sql <<< "SELECT count(*) FROM orders WHERE paid_attempt_id IS NOT NULL"
  fi
}

odenen_orani_denetle() {
  local odenen=$1 akis=$2 yuzde=$3 alt_sinir yuzde_gercek
  en_az "tamamlanan akış" "$akis" 1
  if sayi_mi "$akis"; then
    alt_sinir=$(awk -v a="$akis" -v y="$yuzde" 'BEGIN { n = int((a * y + 99) / 100); print (n < 1 ? 1 : n) }')
  else
    alt_sinir=$akis
  fi
  en_az "ödenen sipariş ($akis akışın en az %$yuzde'si)" "$odenen" "$alt_sinir"
  yuzde_gercek=$(awk -v a="$odenen" -v b="$akis" 'BEGIN { printf "%.1f", ((b + 0) > 0 ? (a + 0) * 100 / (b + 0) : 0) }')
  not_al "ödenen sipariş $odenen/$akis (%$yuzde_gercek)"
}

satin_alma_denetle() {
  local akis odenen
  akis=$(k6_degeri iterations count)
  odenen=$(odenen_siparis_sayisi)
  odenen_orani_denetle "$odenen" "$akis" "$ODENEN_EN_AZ_YUZDE"
  not_al "koltuk bulamayan akış $(k6_degeri koltuk_bulunamadi count)"
  not_al "başlatılamayan akış $(k6_degeri dropped_iterations count)"
}

denetle() {
  local bas=$SECONDS cikti
  if cikti=$(bash chaos/denetle.sh "$1" 2>&1); then
    en_cok "durulma süresi" $((SECONDS - bas)) "$1"
    not_al "durulma $((SECONDS - bas)) sn"
  else
    hata "denetim: $(tail -4 <<< "$cikti")"
  fi
  [ ! -f "$OZET" ] || satin_alma_denetle
}

ara_denetim() {
  sql -v now="now()" < app/src/test/resources/invariants.sql >> "$GUNLUK/ihlal.txt" 2>&1 \
    || echo "ara denetim çalışmadı" >> "$GUNLUK/ihlal.txt"
  echo >> "$GUNLUK/ara-denetim.txt"
}

ara_denetimleri_oku() {
  [ ! -s "$GUNLUK/ihlal.txt" ] || hata "yük sürerken: $(head -3 "$GUNLUK/ihlal.txt")"
  en_az "ara denetim sayısı" "$(wc -l < "$GUNLUK/ara-denetim.txt")" $((SURE_SN / $1 / 2))
}

bekleyen_olay_yaz() {
  local deger
  deger=$(olcum "${ORNEK_PORTLARI[1]}" outbox.pending)
  sayi_mi "$deger" && echo "$deger" >> "$GUNLUK/outbox.txt" || true
}

bol() {
  sayi_mi "$1" && sayi_mi "$2" && awk -v b="$2" 'BEGIN { exit !(b + 0 != 0) }' || { echo 0; return 0; }
  awk -v a="$1" -v b="$2" 'BEGIN { printf "%.1f", a / b }'
}

en_buyuk() { awk '/^-?[0-9]+([.][0-9]+)?([eE][+-]?[0-9]+)?$/' "$1" 2> /dev/null | sort -g | tail -1; }

posta_karsilastir() {
  local kip=$1 posta_dosyasi=$2 odeyen_dosyasi=$3 odeyen eksik
  odeyen=$(awk 'NF { n++ } END { print n + 0 }' "$odeyen_dosyasi")
  en_az "e-posta denetlenecek PAID sipariş" "$odeyen" 1
  [ "$odeyen" -gt 0 ] || return 0
  eksik=$(awk -v kip="$kip" '
    { sub(/\r$/, "") }
    FILENAME == ARGV[1] { if ($0 != "") sayi[$1]++; next }
    $0 != "" { n = sayi[$1] + 0; if ((kip == "tam" && n != 1) || (kip != "tam" && n < 1)) eksik++ }
    END { print eksik + 0 }
  ' "$posta_dosyasi" "$odeyen_dosyasi")
  esit "bilet e-postası sayısı yanlış olan sipariş" "$eksik" 0
}

posta_denetle() {
  local bas=0 adet=1
  : > "$GUNLUK/posta.txt"
  while [ "$adet" -gt 0 ]; do
    curl -fs "http://127.0.0.1:8025/api/v1/messages?limit=1000&start=$bas" > "$GUNLUK/posta.json"
    jq -r '.messages[] | select(.Subject | startswith("Biletleriniz")) | .To[0].Address' "$GUNLUK/posta.json" \
      | tr -d '\r' >> "$GUNLUK/posta.txt"
    adet=$(jq '.messages | length' "$GUNLUK/posta.json" | tr -d '\r')
    bas=$((bas + adet))
  done
  sql <<< "SELECT u.email FROM orders o JOIN app_user u ON u.id = o.user_id WHERE o.status = 'PAID'" \
    | tr -d '\r' > "$GUNLUK/odeyen.txt"
  posta_karsilastir "$1" "$GUNLUK/posta.txt" "$GUNLUK/odeyen.txt"
}
