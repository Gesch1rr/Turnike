#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

boyut=${1:-} senaryo=${2:-}
case $senaryo in
  yuk*) betik=load/$senaryo.sh ;;
  kaos*) betik=chaos/$senaryo.sh ;;
  *) betik= ;;
esac
if [[ $boyut != kucuk && $boyut != tam ]] || [ ! -f "$betik" ]; then
  echo "kullanım: load/kos.sh <kucuk|tam> <yuk02 | yuk02b | yuk03..yuk06 | kaos01..kaos09>"
  exit 2
fi

if [ "$boyut" = kucuk ]; then
  case $senaryo in
    yuk02|yuk02b) export KULLANICI=100 KOLTUK=500 ACILIS_SN=15 SURE_SN=20 ;;
    yuk03) export SURE_SN=45 TEPE_HIZ=10 KOLTUK=2000 ;;
    yuk04) export SURE_SN=30 OKUMA_HIZI=15 REZERVASYON_HIZI=10 KOLTUK=1000 ;;
    yuk05) export VUS=50 HAZIRLIK_SN=10 TEKRAR=1 ;;
    yuk06) export SURE_SN=45 SABIT_HIZ=10 ETKINLIK_SN=20 KOLTUK=1000 OLCUM_ARASI_SN=10 ;;
    kaos03) export ZAMAN_YUZDESI=35 SABIT_HIZ=10 SIPARIS=20 ;;
    kaos08) export SABIT_HIZ=10 SIPARIS=1000 ;;
    kaos*) export ZAMAN_YUZDESI=35 SABIT_HIZ=10 ;;
  esac
fi
exec bash "$betik"
