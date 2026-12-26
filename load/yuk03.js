import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter } from 'k6/metrics';
import {
  adminGirisi, bosKoltuklar, dogrulukEsikleri, etkinlikAc, guvenliAkis, hesap, israrliIstek, izlenen, kod,
  koltukKimlikleri, ozetIstatistikleri, ozetYaz, rastgeleSec, yukBasladi,
} from './ortak.js';

const KOLTUK = Number(__ENV.KOLTUK || 20000);
const SABIT_HIZ = Number(__ENV.SABIT_HIZ || 0);
const SURE_SN = Number(__ENV.SURE_SN || 360);
const TEPE_HIZ = Number(__ENV.TEPE_HIZ || 40);
const SINIRDA_ORANI = Number(__ENV.SINIRDA_ORANI || 0);
const KOLTUK_DENEMESI = 10;
const KARTLAR = [
  ['tok_ok', 40], ['tok_async_ok', 12], ['tok_declined', 10], ['tok_timeout_ok', 9], ['tok_late_ok', 7],
  ['tok_timeout_lost', 6], ['tok_no_webhook', 5], ['tok_out_of_order', 4], ['tok_dup_webhook', 4],
  ['tok_wrong_amount', 3],
];

const farkliDeneme = new Counter('farkli_deneme');
const koltukBulunamadi = new Counter('koltuk_bulunamadi');
const odenen = new Counter('odenen');

const vuAyari = { preAllocatedVUs: 200, maxVUs: 1000, gracefulStop: '90s' };
export const sabitYuk = {
  executor: 'constant-arrival-rate', rate: SABIT_HIZ, timeUnit: '1s', duration: `${SURE_SN}s`, ...vuAyari,
};
const artanYuk = {
  executor: 'ramping-arrival-rate', startRate: Math.min(5, TEPE_HIZ), timeUnit: '1s', ...vuAyari,
  stages: [
    { target: TEPE_HIZ, duration: `${Math.round((SURE_SN * 5) / 6)}s` },
    { target: TEPE_HIZ, duration: `${Math.round(SURE_SN / 6)}s` },
  ],
};

export const satinAlmaEsikleri = {
  ...dogrulukEsikleri,
  farkli_deneme: ['count==0'],
  ...izlenen(
    ['cevap{name:odeme}', 'cevap{kod:503_PAYMENT_UNAVAILABLE}', 'cevap{kod:503_BUSY}', 'cevap{kod:409_HOLD_EXPIRED}'],
    ['http_req_duration{name:odeme}', 'http_req_duration{name:rezervasyon}'],
  ),
};

export const options = {
  scenarios: { satin_alma: SABIT_HIZ ? sabitYuk : artanYuk },
  noConnectionReuse: __ENV.BAGLANTI_YENILE === 'evet',
  dns: { ttl: '1s' },
  summaryTrendStats: ozetIstatistikleri,
  setupTimeout: '3m',
  thresholds: {
    ...satinAlmaEsikleri,
    ...izlenen(
      [
        'cevap{name:rezervasyon,dilim:normal}',
        'cevap{name:rezervasyon,dilim:kapali}',
        'cevap{name:rezervasyon,dilim:donma}',
      ],
      [
        'http_req_duration{name:rezervasyon,dilim:normal}',
        'http_req_duration{name:rezervasyon,dilim:kapali}',
        'http_req_duration{name:rezervasyon,dilim:donma}',
      ],
    ),
  },
};

export { ozetYaz as handleSummary };

function kartSec() {
  let kalan = Math.random() * 100;
  return KARTLAR.find(([, pay]) => (kalan -= pay) < 0)[0];
}

function siradakiKoltuklar(koltuklar, sira) {
  const adet = (sira % 3) + 1;
  const bas = Math.floor(sira / 3) * 6 + [0, 1, 3][sira % 3];
  return Array.from({ length: adet }, (_, i) => koltuklar[(bas + i) % koltuklar.length]);
}

function rezerveEt(token, etkinlik, sira) {
  let seatIds = siradakiKoltuklar(etkinlik.koltuklar, sira);
  const beklenen = ['201', '200', '409_SEAT_CONTENDED', '409_SEAT_UNAVAILABLE'];
  for (let i = 0; i < KOLTUK_DENEMESI && seatIds.length > 0; i++) {
    const r = israrliIstek('rezervasyon', 'POST', `/events/${etkinlik.id}/holds`, { govde: { seatIds }, token, beklenen });
    if (r.status === 201 || r.status === 200) return r.json('holdId');
    if (!kod(r).startsWith('409_SEAT')) return null;
    seatIds = rastgeleSec(bosKoltuklar(etkinlik.id), seatIds.length);
  }
  koltukBulunamadi.add(1);
  return null;
}

function siparisAc(token, holdId) {
  const beklenen = ['201', '200', '409_HOLD_EXPIRED'];
  const r = israrliIstek('siparis', 'POST', '/orders', { govde: { holdId }, token, beklenen });
  if (r.status !== 201 && r.status !== 200) return null;
  const siparisId = r.json('orderId');
  console.log(`kayit siparis ${siparisId}`);
  return siparisId;
}

function ode(token, siparisId, kart, anahtar) {
  const secenek = {
    govde: { cardToken: kart }, token, anahtar, beklenen: ['201', '202', '409_ORDER_EXPIRED', '409_ORDER_CLOSED'],
  };
  const yolla = () => israrliIstek('odeme', 'POST', `/orders/${siparisId}/payments`, secenek);
  const ilk = yolla();
  if (ilk.status !== 201 && ilk.status !== 202) return null;
  console.log(`kayit deneme ${ilk.json('attemptId')}`);
  if (Math.random() < 0.2) {
    const tekrar = yolla();
    if (tekrar.status < 300 && tekrar.json('attemptId') !== ilk.json('attemptId')) farkliDeneme.add(1);
  }
  return ilk.json();
}

function siparisDurumu(token, siparisId) {
  const r = israrliIstek('siparis_oku', 'GET', `/orders/${siparisId}`, { token, beklenen: ['200'] });
  return r.status === 200 ? r.json('status') : null;
}

export function satinAl(etkinlik, sira, hesapNo) {
  const token = hesap(hesapNo);
  const holdId = rezerveEt(token, etkinlik, sira);
  if (!holdId) return;
  if (Math.random() < SINIRDA_ORANI) sleep(17 + Math.random() * 6);
  const siparisId = siparisAc(token, holdId);
  if (!siparisId) return;
  let odeme = ode(token, siparisId, kartSec(), `${siparisId}-1`);
  if (odeme && odeme.status === 'DECLINED') odeme = ode(token, siparisId, 'tok_ok', `${siparisId}-2`);
  if (!odeme) return;
  let durum = odeme.orderStatus;
  if (durum === 'PENDING_PAYMENT') {
    sleep(3);
    durum = siparisDurumu(token, siparisId);
  }
  if (durum !== 'PAID') return;
  odenen.add(1);
  if (Math.random() < 0.1) {
    const secenek = { govde: { expectedStatus: 'PAID' }, token, beklenen: ['200'] };
    israrliIstek('iptal', 'POST', `/orders/${siparisId}/cancel`, secenek);
  }
}

export function setup() {
  const id = etkinlikAc(adminGirisi(), `YUK-03 ${Date.now()}`, KOLTUK);
  const etkinlik = { id, koltuklar: koltukKimlikleri(id) };
  yukBasladi();
  return etkinlik;
}

export default function (etkinlik) {
  const sira = exec.scenario.iterationInTest;
  guvenliAkis(() => satinAl(etkinlik, sira, sira + 1));
}
