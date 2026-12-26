import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import {
  adminGirisi, dogrulukEsikleri, etkinlikAc, guvenliAkis, hesap, israrliIstek, istek, izlenen, koltukKimlikleri,
  ornekSayisi, ozetIstatistikleri, ozetYaz, yukBasladi,
} from './ortak.js';

const KOLTUK = Number(__ENV.KOLTUK || 5000);
const SURE_SN = Number(__ENV.SURE_SN || 120);
const OKUMA_HIZI = Number(__ENV.OKUMA_HIZI || 300);
const REZERVASYON_HIZI = Number(__ENV.REZERVASYON_HIZI || 20);
const ONBELLEK_SN = 1.5;
const OLCUM_ARASI_SN = 5;
const YANSIMA_SINIRI_MS = 2000;
const HESAP_PAYI = 100;

const bozukHarita = new Counter('bozuk_harita');
const yansimayan = new Counter('yansimayan');
const cevapBayti = new Trend('cevap_bayti');
const yansima = new Trend('yansima', true);

const sabitHiz = (rate, hedef) => ({
  executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration: `${SURE_SN}s`,
  preAllocatedVUs: rate, maxVUs: rate * 4, exec: hedef,
});

export const options = {
  scenarios: {
    okuma: sabitHiz(OKUMA_HIZI, 'haritaOku'),
    rezervasyon: sabitHiz(REZERVASYON_HIZI, 'rezerveEt'),
    olcum: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: `${SURE_SN}s`, exec: 'yansimayiOlc' },
  },
  summaryTrendStats: ozetIstatistikleri,
  setupTimeout: '2m',
  thresholds: {
    ...dogrulukEsikleri,
    bozuk_harita: ['count==0'],
    yansimayan: ['count==0'],
    yansima: ['max>0', 'max<=2000'],
    ...izlenen(['cevap{name:harita}'], ['http_req_duration{name:harita}']),
  },
};

export { ozetYaz as handleSummary };

export function setup() {
  const id = etkinlikAc(adminGirisi(), 'YUK-04', KOLTUK);
  const etkinlik = { id, koltuklar: koltukKimlikleri(id) };
  sleep(ONBELLEK_SN);
  yukBasladi();
  return etkinlik;
}

function koltukAl(etkinlik, koltuk, hesapNo) {
  const secenek = { govde: { seatIds: [koltuk] }, token: hesap(hesapNo), beklenen: ['201'] };
  return israrliIstek('rezervasyon', 'POST', `/events/${etkinlik.id}/holds`, secenek).status === 201;
}

export function haritaOku(etkinlik) {
  const r = istek('harita', 'GET', `/events/${etkinlik.id}/seats`, { beklenen: ['200'] });
  if (r.status !== 200 || r.json('seats.#') !== KOLTUK) {
    bozukHarita.add(1);
    return;
  }
  cevapBayti.add(r.body.length);
}

export function rezerveEt(etkinlik) {
  const sira = exec.scenario.iterationInTest;
  koltukAl(etkinlik, etkinlik.koltuklar[sira], sira + 1);
}

function haritadaDolu(etkinlik, koltuk, ornek) {
  const r = istek('olcum', 'GET', `/events/${etkinlik.id}/seats`, { ornek, beklenen: ['200'] });
  return r.status === 200 && r.json(`seats.#(id==${koltuk}).available`) === false;
}

export function yansimayiOlc(etkinlik) {
  guvenliAkis(() => {
    const kosuBitisi = exec.scenario.startTime + SURE_SN * 1000;
    const ilkHesap = SURE_SN * REZERVASYON_HIZI + HESAP_PAYI;
    for (let i = 0; kosuBitisi - Date.now() >= YANSIMA_SINIRI_MS; i++) {
      const koltuk = etkinlik.koltuklar[KOLTUK - 1 - i];
      if (koltukAl(etkinlik, koltuk, ilkHesap + i)) {
        const alindi = Date.now();
        const olcumSonu = alindi + YANSIMA_SINIRI_MS + 1000;
        let bekleyen = Array.from({ length: ornekSayisi }, (_, ornek) => ornek);
        while (bekleyen.length > 0 && Date.now() < olcumSonu) {
          bekleyen = bekleyen.filter((ornek) => !haritadaDolu(etkinlik, koltuk, ornek));
          if (bekleyen.length > 0) sleep(0.1);
        }
        if (bekleyen.length === 0) {
          yansima.add(Date.now() - alindi);
        } else {
          yansimayan.add(1);
        }
      }
      if (kosuBitisi - Date.now() < OLCUM_ARASI_SN * 1000 + YANSIMA_SINIRI_MS) break;
      sleep(OLCUM_ARASI_SN);
    }
  });
}
