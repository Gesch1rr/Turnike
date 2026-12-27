set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

NORMAL_SURELER=compose.yaml,load/compose.yuk.yaml
KISA_SURELER=$NORMAL_SURELER,chaos/compose.test.yaml
ORNEK_PORTLARI=(8081 8082)
ODENEN_EN_AZ_YUZDE=${ODENEN_EN_AZ_YUZDE:-50}
HATALAR=()
OZET_SATIRLARI=()
ARKA_PLAN=()
K6=(k6)

[ -f .env ] || { echo ".env yok, .env.example dosyasından oluşturulmalı"; exit 1; }
set -a
. <(tr -d '\r' < .env)
ADMIN_EMAIL=$BOOTSTRAP_ADMIN_EMAIL
ADMIN_PASSWORD=$BOOTSTRAP_ADMIN_PASSWORD
COMPOSE_PATH_SEPARATOR=,
COMPOSE_PROJECT_NAME=turnike-yuk
MSYS_NO_PATHCONV=1
set +a

hata() { HATALAR+=("$1"); echo "  HATA: $1"; }
not_al() { OZET_SATIRLARI+=("$1"); echo "  $1"; }
sayi_mi() { [[ "$1" =~ ^-?[0-9]+([.][0-9]+)?([eE][+-]?[0-9]+)?$ ]]; }
bir_fazla() { sayi_mi "$1" && awk -v a="$1" 'BEGIN { print int(a) + 1 }' || echo "$1"; }
esit() {
  case "$2|$3" in
    *OLCUM_HATASI*) hata "$1: ölçüm okunamadı ($2 / $3)"; return 0 ;;
  esac
  [ "$2" = "$3" ] || hata "$1: beklenen $3, bulunan $2"
}
en_cok() {
  sayi_mi "$2" && sayi_mi "$3" || { hata "$1: sayı bekleniyordu, bulunan '$2' (sınır '$3')"; return 0; }
  awk -v a="$2" -v b="$3" 'BEGIN { exit !(a + 0 <= b + 0) }' || hata "$1: en çok $3 olmalı, bulunan $2"
}
en_az() {
  sayi_mi "$2" && sayi_mi "$3" || { hata "$1: sayı bekleniyordu, bulunan '$2' (sınır '$3')"; return 0; }
  awk -v a="$2" -v b="$3" 'BEGIN { exit !(a + 0 >= b + 0) }' || hata "$1: en az $3 olmalı, bulunan $2"
}
birlestir() {
  local ayrac=$1 sonuc=$2 parca
  shift 2
  for parca; do sonuc+=$ayrac$parca; done
  echo "${sonuc//$'\n'/ }"
}

makine_bilgisi() {
  local cekirdek docker_bilgi docker_cekirdek docker_bellek k6_surum
  cekirdek=$(nproc 2> /dev/null || echo "${NUMBER_OF_PROCESSORS:-?}")
  docker_bilgi=$(docker info --format '{{.NCPU}} {{.MemTotal}}' 2> /dev/null | tr -d '\r' || echo "? 0")
  read -r docker_cekirdek docker_bellek <<< "$docker_bilgi"
  if sayi_mi "$docker_bellek" && [ "$docker_bellek" != 0 ]; then
    docker_bellek=$(awk -v b="$docker_bellek" 'BEGIN { printf "%.1f GB", b / 1073741824 }')
  else
    docker_bellek=?
  fi
  if [ "${K6[0]}" = k6 ]; then
    k6_surum=$(k6 version 2> /dev/null | head -1 | awk '{ print $2 }' | tr -d '\r')
  else
    k6_surum="v${K6_SURUMU:-2.4.0}"
  fi
  echo "makine: $cekirdek çekirdek, Docker $docker_cekirdek çekirdek $docker_bellek, k6 ${k6_surum:-?}"
}

senaryo() {
  SENARYO=$1
  GUNLUK=load/logs/$1
  rm -rf "$GUNLUK"
  mkdir -p "$GUNLUK"
  export OZET=$GUNLUK/ozet.json
  echo "$SENARYO başladı, yaklaşık $2 saniye sürer"
  not_al "$(makine_bilgisi)"
  trap bitis EXIT
}

bitis() {
  local kod=$?
  trap - EXIT
  set +e
  [ "$kod" = 0 ] || hata "betik $kod koduyla yarıda kaldı"
  for surec in "${ARKA_PLAN[@]}"; do kill "$surec" 2> /dev/null; done
  if [ ${#HATALAR[@]} = 0 ]; then
    docker compose down -v > /dev/null 2>&1
    echo "$SENARYO GEÇTİ, $SECONDS saniye: $(birlestir ' | ' "${OZET_SATIRLARI[@]}")"
    exit 0
  fi
  docker compose logs --no-color > "$GUNLUK/uygulama.log" 2>&1
  echo "$SENARYO KALDI, $SECONDS saniye: $(birlestir ' | ' "${HATALAR[@]}")"
  echo "Ortam açık bırakıldı, kapatmak için: docker compose -p $COMPOSE_PROJECT_NAME down -v"
  exit 1
}

ortam_ac() {
  export COMPOSE_FILE=$1
  docker compose down -v --remove-orphans > /dev/null 2>&1
  docker compose up -d --build --wait > "$GUNLUK/compose.log" 2>&1 || { tail -5 "$GUNLUK/compose.log"; return 1; }
  sql <<< "CREATE EXTENSION IF NOT EXISTS pg_stat_statements"
  sql -v adet="$2" < load/hesaplar.sql
  ADMIN_TOKEN=$(jq -n '{email: env.ADMIN_EMAIL, password: env.ADMIN_PASSWORD}' \
    | curl -fs --json @- "http://127.0.0.1:${ORNEK_PORTLARI[0]}/api/v1/auth/login" | jq -r .accessToken | tr -d '\r')
  degismezler_denetle "yükten önce"
}

sql() { docker compose exec -T postgres psql -U bilet -d bilet -qAt -v ON_ERROR_STOP=1 "$@"; }

admin_istegi() {
  curl -s -o "$GUNLUK/admin.json" -w '%{http_code}' -H "Authorization: Bearer $ADMIN_TOKEN" -X "$1" \
    "http://127.0.0.1:${ORNEK_PORTLARI[0]}/api/v1/admin$2"
}

k6_baslat() {
  "${K6[@]}" run --quiet --log-format raw --console-output "$GUNLUK/k6.log" "$@" 2> "$GUNLUK/k6-hata.log" &
  K6_SURECI=$!
  ARKA_PLAN+=("$K6_SURECI")
}

k6_bekle() {
  local kod=0
  wait "$K6_SURECI" || kod=$?
  [ "$kod" = 0 ] || [ "$kod" = 99 ] || { tail -n 5 "$GUNLUK/k6-hata.log" "$GUNLUK/k6.log"; return "$kod"; }
}

k6_kos() { k6_baslat "$@"; k6_bekle; }

esikleri_denetle() {
  local kalanlar
  kalanlar=$(jq -r 'to_entries[] | .key as $ad | .value.thresholds // {} | to_entries[]
    | select(.value.ok | not) | "\($ad) \(.key)"' "$OZET" | tr -d '\r')
  [ -z "$kalanlar" ] || hata "k6 koşulu: $(birlestir '' "$kalanlar") $(grep -m1 -e '->' "$GUNLUK/k6.log" || true)"
}

k6_degeri() { jq -r --arg ad "$1" --arg alan "$2" '.[$ad].values[$alan] // 0 | . * 100 | round / 100' "$OZET" | tr -d '\r'; }

tekrarla() {
  local aralik=$1
  shift
  while :; do "$@" || true; sleep "$aralik"; done
}

arka_planda() {
  "$@" &
  ARKA_PLAN+=($!)
}

. "$(dirname "${BASH_SOURCE[0]}")/denetim.sh"
