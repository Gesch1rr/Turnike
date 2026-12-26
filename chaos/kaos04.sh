#!/usr/bin/env bash
. "$(dirname "$0")/ortak.sh"
ODENEN_EN_AZ_YUZDE=20

inceleme_bekleyenleri_yenile() {
  local iade adet=0
  esit "iade listesi" "$(admin_istegi GET "/refunds?status=MANUAL_REVIEW")" 200
  jq -r '.items[].refundId' "$GUNLUK/admin.json" | tr -d '\r' > "$GUNLUK/inceleme.txt"
  while read -r iade; do
    esit "iade yenileme" "$(admin_istegi POST "/refunds/$iade/retry")" 202
    adet=$((adet + 1))
  done < "$GUNLUK/inceleme.txt"
  not_al "elle yenilenen iade $adet"
}

kesinti_sayisi() { sql -v bas="$kesinti" -v son="$donus" <<< "$1"; }

export KOLTUK=$(($(olcekli 300) * ${SABIT_HIZ:-15} * 4 / 3))
kaos_ac KAOS-04 300 240
yuk_baslat
an 60 "PSP donduruluyor"
kesinti=$(db_saati)
dc pause fake-psp
an 240 "PSP çözülüyor"
donus=$(db_saati)
dc unpause fake-psp
yuk_bekle
inceleme_bekleyenleri_yenile
denetle 240

en_az "PSP yokken açılan sipariş" \
  "$(kesinti_sayisi "SELECT count(*) FROM orders WHERE created_at BETWEEN :'bas' AND :'son'")" "$(pencere_alt_siniri 60 240)"
en_az "PSP yokken süresi dolan sipariş" \
  "$(kesinti_sayisi "SELECT count(*) FROM orders WHERE status = 'EXPIRED' AND updated_at BETWEEN :'bas' AND :'son'")" 1
en_az "yeniden satılan koltuk" "$(sql < chaos/yeniden-satilan.sql)" 1
not_al "geç gelen para iadesi $(sql <<< "SELECT count(*) FROM refund WHERE reason = 'LATE_PAYMENT'")"
not_al "sipariş kapanma gecikmesi $(sql < chaos/kapanma-gecikmesi.sql)"
not_al "503 ödeme $(k6_degeri 'cevap{kod:503_PAYMENT_UNAVAILABLE}' count)"
