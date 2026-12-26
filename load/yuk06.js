import exec from 'k6/execution';
import {
  adminGirisi, etkinlikAc, etkinlikBul, guvenliAkis, izlenen, koltukKimlikleriOku, ozetIstatistikleri, ozetYaz,
  yukBasladi,
} from './ortak.js';
import { sabitYuk, satinAl, satinAlmaEsikleri } from './yuk03.js';

const SURE_SN = Number(__ENV.SURE_SN);
const ETKINLIK_SN = Number(__ENV.ETKINLIK_SN || 60);
const KOLTUK = Number(__ENV.KOLTUK || 2000);
const AKIS = Number(__ENV.SABIT_HIZ) * ETKINLIK_SN;
const SON_ETKINLIK = Math.ceil(SURE_SN / ETKINLIK_SN) - 1;

const etkinlikAdi = (no) => `YUK-06 ${no}`;

export const options = {
  scenarios: {
    satin_alma: sabitYuk,
    yeni_etkinlik: {
      executor: 'constant-arrival-rate', rate: 1, timeUnit: `${ETKINLIK_SN}s`, duration: `${SURE_SN}s`,
      preAllocatedVUs: 1, maxVUs: 2, exec: 'yeniEtkinlik',
    },
  },
  summaryTrendStats: ozetIstatistikleri,
  thresholds: {
    ...satinAlmaEsikleri,
    ...izlenen([], ['http_req_duration{dilim:ilk}', 'http_req_duration{dilim:son}']),
  },
};

export { ozetYaz as handleSummary };

export function setup() {
  const adminToken = adminGirisi();
  etkinlikAc(adminToken, etkinlikAdi(0), KOLTUK);
  yukBasladi();
  return adminToken;
}

export function yeniEtkinlik(adminToken) {
  const no = exec.scenario.iterationInTest + 1;
  if (no <= SON_ETKINLIK) {
    guvenliAkis(() => etkinlikAc(adminToken, etkinlikAdi(no), KOLTUK, { siraNo: no }));
  }
}

let acikEtkinlik = {};

function etkinligeGec(no) {
  if (acikEtkinlik.no !== no) {
    const id = etkinlikBul(etkinlikAdi(no));
    acikEtkinlik = { no, id, koltuklar: koltukKimlikleriOku(id) };
  }
  return acikEtkinlik;
}

export default function () {
  const sira = exec.scenario.iterationInTest;
  const no = Math.min(Math.floor(sira / AKIS), SON_ETKINLIK);
  guvenliAkis(() => satinAl(etkinligeGec(no), sira - no * AKIS, sira + 1));
}
