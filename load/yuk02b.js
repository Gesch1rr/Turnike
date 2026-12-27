import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter } from 'k6/metrics';
import {
  adminGirisi, dogrulukEsikleri, etkinlikAc, hesap, istek, izlenen, koltukKimlikleri, ozetIstatistikleri, ozetYaz,
  rastgeleSec, yukBasladi,
} from './ortak.js';

const KULLANICI = Number(__ENV.KULLANICI || 2000);
const KOLTUK = Number(__ENV.KOLTUK || 5000);
const ACILIS_SN = Number(__ENV.ACILIS_SN || 60);
const SURE_SN = Number(__ENV.SURE_SN || 60);
const ORNEKLER = (__ENV.ORNEKLER || 'http://127.0.0.1:8081,http://127.0.0.1:8082').split(',');
const ERKEN_GELIS_MS = 2000;
const HARITA_ARALIGI_MS = 1000;
const DENEME = 10;
const BEKLENEN = ['201', '409_SEAT_CONTENDED', '409_SEAT_UNAVAILABLE', '409_EVENT_NOT_ON_SALE'];

const alinanKoltuk = new Counter('alinan_koltuk');
const harita200 = new Counter('harita_200');
const harita304 = new Counter('harita_304');
const haritaHatasi = new Counter('harita_hatasi');

const herKullanici = {
  executor: 'per-vu-iterations', vus: KULLANICI, iterations: 1, maxDuration: `${ACILIS_SN + SURE_SN + 60}s`,
};

export const options = {
  scenarios: {
    satis_acilisi: { ...herKullanici, exec: 'rezervasyon' },
    harita: { ...herKullanici, exec: 'harita' },
  },
  summaryTrendStats: ozetIstatistikleri,
  setupTimeout: '2m',
  thresholds: {
    ...dogrulukEsikleri,
    alinan_koltuk: ['count>0'],
    harita_hatasi: ['count==0'],
    ...izlenen(
      ['cevap{name:rezervasyon}', 'harita_200', 'harita_304',
        ...[...BEKLENEN, '503_BUSY'].map((kod) => `cevap{name:rezervasyon,kod:${kod}}`)],
      ['http_req_duration{name:rezervasyon}', 'http_req_duration{name:harita}'],
    ),
  },
};

export { ozetYaz as handleSummary };

export function setup() {
  const acilis = Date.now() + ACILIS_SN * 1000;
  const etkinlik = etkinlikAc(adminGirisi(), 'YUK-02B', KOLTUK, { satisAcilisi: acilis });
  const koltuklar = koltukKimlikleri(etkinlik);
  yukBasladi();
  return { etkinlik, acilis, koltuklar };
}

export function rezervasyon({ etkinlik, acilis, koltuklar }) {
  const token = hesap(exec.scenario.iterationInTest + 1);
  const bitis = acilis + SURE_SN * 1000;
  sleep(Math.max(0, acilis - ERKEN_GELIS_MS - Date.now()) / 1000);
  for (let i = 0; i < DENEME && Date.now() < bitis; i++) {
    const seatIds = rastgeleSec(koltuklar, 1 + Math.floor(Math.random() * 4));
    const r = istek('rezervasyon', 'POST', `/events/${etkinlik}/holds`, { govde: { seatIds }, token, beklenen: BEKLENEN });
    if (r.status === 201) {
      alinanKoltuk.add(seatIds.length);
      return;
    }
    sleep(0.2 + Math.random() * 0.8);
  }
}

export function harita({ etkinlik, acilis }) {
  const adres = `${ORNEKLER[__VU % ORNEKLER.length]}/api/v1/events/${etkinlik}/seats`;
  const bitis = acilis + SURE_SN * 1000;
  let etiket;
  sleep(Math.max(0, acilis - ERKEN_GELIS_MS + Math.random() * HARITA_ARALIGI_MS - Date.now()) / 1000);
  while (Date.now() < bitis) {
    const bas = Date.now();
    const headers = { 'Accept-Encoding': 'gzip' };
    if (etiket) headers['If-None-Match'] = etiket;
    const r = http.get(adres, { headers, tags: { name: 'harita' }, responseType: 'none' });
    if (r.status === 200) harita200.add(1);
    else if (r.status === 304) harita304.add(1);
    else haritaHatasi.add(1);
    etiket = r.headers.Etag || etiket;
    sleep(Math.max(0, HARITA_ARALIGI_MS - (Date.now() - bas)) / 1000);
  }
}
