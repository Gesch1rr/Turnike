. "$(dirname "${BASH_SOURCE[0]}")/../load/ortak.sh"
ZAMAN_YUZDESI=${ZAMAN_YUZDESI:-100}
IKINCI_HESAPLAR=${SIPARIS:-0}
export SABIT_HIZ=${SABIT_HIZ:-15} KESINTI_VAR=evet

dc() { docker compose "$@" >> "$GUNLUK/compose.log" 2>&1; }
olcekli() { echo $(($1 * ZAMAN_YUZDESI / 100)); }
db_saati() { sql <<< "SELECT clock_timestamp()"; }
son_etkinlik() { sql <<< "SELECT id FROM event WHERE name LIKE '$1%' ORDER BY created_at DESC LIMIT 1"; }

kaos_ac() {
  local ad=$1 yuk_sn=$2 durulma_sn=$3
  export SURE_SN
  SURE_SN=$(olcekli "$yuk_sn")
  AKIS_HESAPLARI=$((SURE_SN * SABIT_HIZ + 100))
  senaryo "$ad" $((SURE_SN + 150 + IKINCI_HESAPLAR / 20))
  echo "  durulma en çok $durulma_sn saniye beklenir"
  ortam_ac "$KISA_SURELER" $((AKIS_HESAPLARI + IKINCI_HESAPLAR))
}

yuk_baslat() {
  k6_baslat load/yuk03.js
  until grep -qs 'yuk basladi' "$GUNLUK/k6.log"; do
    kill -0 "$K6_SURECI" 2> /dev/null || { k6_bekle; return 1; }
    sleep 0.2
  done
  YUK_BASI=$SECONDS
}

an() {
  local hedef=$((YUK_BASI + $(olcekli "$1")))
  while [ "$SECONDS" -lt "$hedef" ]; do sleep 0.2; done
  echo "  $((SECONDS - YUK_BASI)). saniye: $2"
}

yuk_bekle() {
  k6_bekle
  esikleri_denetle
  kayitlari_denetle siparis orders
  kayitlari_denetle deneme payment_attempt
}

kayitlari_denetle() {
  local kayitlar=$GUNLUK/$1.txt kayip
  { grep "^kayit $1 " "$GUNLUK/k6.log" || true; } | tr -d '\r' | cut -d' ' -f3 | sort -u > "$kayitlar"
  en_az "istemcinin aldığı $1" "$(wc -l < "$kayitlar")" 1
  kayip=$({ echo "CREATE TEMP TABLE kayit (id uuid); COPY kayit FROM stdin;"; cat "$kayitlar"; echo '\.'
    echo "SELECT count(*) FROM kayit WHERE id NOT IN (SELECT id FROM $2);"; } | sql)
  esit "istemcinin aldığı ama veritabanında olmayan $1" "$kayip" 0
}

saglik_bekle() {
  local bas=$SECONDS
  until curl -fs "http://127.0.0.1:$1/actuator/health/liveness" > /dev/null; do
    [ $((SECONDS - bas)) -lt 120 ] || { hata "$1 portundaki örnek 120 saniyede açılmadı"; return; }
    sleep 0.5
  done
}

pencerede_odenen() {
  sql <<< "SELECT count(*) FROM payment_attempt WHERE status = 'CAPTURED' AND created_at BETWEEN '$1' AND '$2'"
}

pencere_alt_siniri() {
  local sure=$(($(olcekli "$2") - $(olcekli "$1")))
  awk -v h="$SABIT_HIZ" -v s="$sure" 'BEGIN { n = int((h * s * 30 + 99) / 100); print (n < 1 ? 1 : n) }'
}

odenmis_siparisler_ac() {
  export HESAP_BASI=$AKIS_HESAPLARI ETKINLIK_ADI=$SENARYO KART=$1
  OZET=$GUNLUK/hazirlik.json k6_kos chaos/odenmis_siparis.js
  IKINCI_ETKINLIK=$(son_etkinlik "$SENARYO")
  esit "hazırlanan PAID sipariş" \
    "$(sql <<< "SELECT count(*) FROM orders WHERE event_id = '$IKINCI_ETKINLIK' AND status = 'PAID'")" "$SIPARIS"
}

ikinci_etkinligi_iptal_et() {
  esit "etkinlik iptali" "$(admin_istegi POST "/events/$IKINCI_ETKINLIK/cancel")" 200
}

iptal_sonucunu_denetle() {
  local sonuc
  sonuc=$(sql -v etkinlik="$IKINCI_ETKINLIK" < chaos/iptal-sonucu.sql)
  esit "REFUNDED|VOID|SUCCEEDED|iadeli sipariş" "$sonuc" "$SIPARIS|$SIPARIS|$SIPARIS|$SIPARIS"
}
