import { sleep } from 'k6';
import { Counter } from 'k6/metrics';
import {
  adminGirisi, bosKoltuklar, dogrulukEsikleri, etkinlikAc, hesap, istek, izlenen, ozetIstatistikleri, ozetYaz,
  rastgeleSec, yukBasladi,
} from './ortak.js';

const KULLANICI = Number(__ENV.KULLANICI || 2000);
const KOLTUK = Number(__ENV.KOLTUK || 5000);
const ACILIS_SN = Number(__ENV.ACILIS_SN || 60);
const SURE_SN = Number(__ENV.SURE_SN || 60);
const ERKEN_GELIS_MS = 2000;
const DENEME = 10;
const BEKLENEN = ['201', '409_SEAT_CONTENDED', '409_SEAT_UNAVAILABLE', '409_EVENT_NOT_ON_SALE'];

const alinanKoltuk = new Counter('alinan_koltuk');

export const options = {
  scenarios: {
    satis_acilisi: {
      executor: 'per-vu-iterations', vus: KULLANICI, iterations: 1, maxDuration: `${ACILIS_SN + SURE_SN + 60}s`,
    },
  },
  summaryTrendStats: ozetIstatistikleri,
  setupTimeout: '2m',
  thresholds: {
    ...dogrulukEsikleri,
    alinan_koltuk: ['count>0'],
    ...izlenen(
      ['cevap{name:rezervasyon}', ...[...BEKLENEN, '503_BUSY'].map((kod) => `cevap{name:rezervasyon,kod:${kod}}`)],
      ['http_req_duration{name:rezervasyon}'],
    ),
  },
};

export { ozetYaz as handleSummary };

export function setup() {
  const acilis = Date.now() + ACILIS_SN * 1000;
  const etkinlik = etkinlikAc(adminGirisi(), 'YUK-02', KOLTUK, { satisAcilisi: acilis });
  yukBasladi();
  return { etkinlik, acilis };
}

export default function ({ etkinlik, acilis }) {
  const token = hesap(__VU);
  const bitis = acilis + SURE_SN * 1000;
  sleep(Math.max(0, acilis - ERKEN_GELIS_MS - Date.now()) / 1000);
  for (let i = 0; i < DENEME && Date.now() < bitis; i++) {
    const seatIds = rastgeleSec(bosKoltuklar(etkinlik), 1 + Math.floor(Math.random() * 4));
    if (seatIds.length === 0) return;
    const r = istek('rezervasyon', 'POST', `/events/${etkinlik}/holds`, { govde: { seatIds }, token, beklenen: BEKLENEN });
    if (r.status === 201) {
      alinanKoltuk.add(seatIds.length);
      return;
    }
    sleep(0.2 + Math.random() * 0.8);
  }
}
