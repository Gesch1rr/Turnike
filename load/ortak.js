import http from 'k6/http';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter } from 'k6/metrics';

const ORNEKLER = (__ENV.ORNEKLER || 'http://127.0.0.1:8081,http://127.0.0.1:8082').split(',');
const KESINTI_VAR = __ENV.KESINTI_VAR === 'evet';
const VAZGECME_MS = Number(__ENV.VAZGECME_SN || 60) * 1000;
const GUN_MS = 86400000;
const GECICI_KODLAR = ['503_BUSY', '503_PAYMENT_UNAVAILABLE', '429_RATE_LIMITED'];
const DILIMLER = (__ENV.DILIMLER || '').split(',').filter(Boolean).map((parca) => {
  const [ad, bas, son] = parca.split(/[:-]/);
  return { ad, bas: Number(bas), son: Number(son) };
});

export const ornekSayisi = ORNEKLER.length;

const cevap = new Counter('cevap');
const beklenmeyen = new Counter('beklenmeyen');
const sunucuHatasi = new Counter('sunucu_hatasi');
const baglantiHatasi = new Counter('baglanti_hatasi');
const yarimKalan = new Counter('yarim_kalan');
const vazgecilen = new Counter('vazgecilen');
const akisHatasi = new Counter('akis_hatasi');

export const dogrulukEsikleri = {
  beklenmeyen: ['count==0'],
  vazgecilen: ['count==0'],
  akis_hatasi: ['count==0'],
  ...(__ENV.SUNUCU_HATASI_SERBEST === 'evet' ? {} : { sunucu_hatasi: ['count==0'] }),
  ...(KESINTI_VAR ? {} : { baglanti_hatasi: ['count==0'] }),
  ...(__ENV.YARIM_KALAN_YASAK === 'evet' ? { yarim_kalan: ['count==0'] } : {}),
};

export function guvenliAkis(fn) {
  try {
    return fn();
  } catch (e) {
    akisHatasi.add(1);
    console.error(`akis hatasi -> ${e}`);
    throw e;
  }
}

export const ozetIstatistikleri = ['avg', 'med', 'p(95)', 'p(99)', 'max'];

export function izlenen(sayaclar, sureler) {
  const esikler = {};
  sayaclar.forEach((ad) => { esikler[ad] = ['count>=0']; });
  sureler.forEach((ad) => { esikler[ad] = ['max>=0']; });
  return esikler;
}

export function ozetYaz(veri) {
  return { [__ENV.OZET || 'load/logs/ozet.json']: JSON.stringify(veri.metrics) };
}

export function hesap(no) {
  const kimlik = `00000000-0000-4000-8000-${no.toString(16).padStart(12, '0')}`;
  const simdi = Math.floor(Date.now() / 1000);
  const parcalar = [
    { alg: 'HS256', typ: 'JWT' },
    { sub: kimlik, role: 'USER', iss: 'bilet', iat: simdi, exp: simdi + 3600 },
  ].map((parca) => encoding.b64encode(JSON.stringify(parca), 'rawurl')).join('.');
  return `${parcalar}.${crypto.hmac('sha256', __ENV.JWT_SECRET, parcalar, 'base64rawurl')}`;
}

function gonder(ornek, yontem, yol, { govde, token, anahtar, etiketler } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (anahtar) headers['Idempotency-Key'] = anahtar;
  if (yontem === 'GET' && yol.endsWith('/seats')) headers['Accept-Encoding'] = 'gzip';
  const adres = `${ORNEKLER[ornek % ORNEKLER.length]}/api/v1${yol}`;
  return http.request(yontem, adres, govde ? JSON.stringify(govde) : null, { headers, tags: etiketler });
}

export function kod(cevabi) {
  if (cevabi.status === 0) return 'baglanti';
  if (cevabi.status < 400) return String(cevabi.status);
  let hata;
  try {
    hata = cevabi.json('code');
  } catch (_) {
    hata = 'govdesiz';
  }
  return `${cevabi.status}_${hata}`;
}

function gecerliDilim() {
  const saniye = (Date.now() - exec.scenario.startTime) / 1000;
  const dilim = DILIMLER.find(({ bas, son }) => saniye >= bas && saniye < son);
  return dilim ? { dilim: dilim.ad } : {};
}

let siradakiOrnek = __VU;

export function istek(ad, yontem, yol, secenek = {}) {
  const ornek = secenek.ornek === undefined ? siradakiOrnek++ : secenek.ornek;
  const etiketler = { name: ad, ...gecerliDilim() };
  const r = gonder(ornek, yontem, yol, { ...secenek, etiketler });
  const sonuc = kod(r);
  cevap.add(1, { ...etiketler, kod: sonuc });
  if (r.status === 0) {
    baglantiHatasi.add(1);
    if (/EOF|reset|forcibly closed|aborted/i.test(r.error)) yarimKalan.add(1);
    console.warn(`${ad} -> ${r.error}`);
  } else if (r.status >= 500 && r.status !== 503) {
    sunucuHatasi.add(1);
    console.warn(`${ad} -> ${sonuc}`);
  } else if (!GECICI_KODLAR.includes(sonuc) && !secenek.beklenen.includes(sonuc)) {
    beklenmeyen.add(1);
    console.warn(`${ad} -> ${sonuc} ${r.body}`);
  }
  return r;
}

export function israrliIstek(ad, yontem, yol, secenek) {
  const sonAn = Date.now() + VAZGECME_MS;
  while (true) {
    const r = istek(ad, yontem, yol, secenek);
    const kesinti = r.status === 0 || r.status >= 500;
    if (!GECICI_KODLAR.includes(kod(r)) && !(KESINTI_VAR && kesinti)) return r;
    if (Date.now() > sonAn) {
      vazgecilen.add(1);
      return r;
    }
    sleep(Number(r.headers['Retry-After'] || 1));
  }
}

function hazirlikIstegi(yontem, yol, secenek) {
  const r = gonder(0, yontem, yol, secenek);
  if (r.status === 0 || r.status >= 400) throw new Error(`${yontem} ${yol} -> ${r.status} ${r.error} ${r.body}`);
  return r;
}

export function adminGirisi() {
  const govde = { email: __ENV.ADMIN_EMAIL, password: __ENV.ADMIN_PASSWORD };
  return hazirlikIstegi('POST', '/auth/login', { govde }).json('accessToken');
}

export function etkinlikAc(token, ad, koltukSayisi, { satisAcilisi, siraNo = 0 } = {}) {
  const simdi = Date.now();
  const tarih = (ms) => new Date(ms).toISOString();
  const etkinlik = {
    name: ad,
    venueName: 'Salon',
    maxSeatsPerUser: 6,
    startsAt: tarih(simdi + 30 * GUN_MS + siraNo * 60000),
    salesOpenAt: tarih(satisAcilisi || simdi - GUN_MS),
    salesCloseAt: tarih(simdi + 29 * GUN_MS),
  };
  const id = hazirlikIstegi('POST', '/admin/events', { govde: etkinlik, token }).json('eventId');
  const seats = Array.from({ length: koltukSayisi }, (_, i) => ({
    section: 'A', row: String(Math.floor(i / 50) + 1), number: (i % 50) + 1, priceMinor: 10000, blocked: false,
  }));
  hazirlikIstegi('POST', `/admin/events/${id}/seats`, { govde: { seats }, token });
  hazirlikIstegi('POST', `/admin/events/${id}/publish`, { token });
  return id;
}

export function koltukKimlikleri(etkinlikId) {
  return hazirlikIstegi('GET', `/events/${etkinlikId}/seats`).json('seats.#.id');
}

export function koltukKimlikleriOku(etkinlikId) {
  const r = israrliIstek('harita', 'GET', `/events/${etkinlikId}/seats`, { beklenen: ['200'] });
  if (r.status !== 200) throw new Error(`GET /events/${etkinlikId}/seats -> ${r.status} ${r.error} ${r.body}`);
  return r.json('seats.#.id');
}

export function etkinlikBul(ad) {
  const r = israrliIstek('etkinlikler', 'GET', '/events?limit=100', { beklenen: ['200'] });
  if (r.status !== 200) throw new Error(`GET /events -> ${r.status} ${r.error} ${r.body}`);
  const id = r.json(`items.#(name=="${ad}").id`);
  if (!id) throw new Error(`etkinlik bulunamadi -> ${ad}`);
  return id;
}

export function bosKoltuklar(etkinlikId) {
  const r = israrliIstek('harita', 'GET', `/events/${etkinlikId}/seats`, { beklenen: ['200'] });
  return r.status === 200 ? r.json('seats.#(available==true)#.id') : [];
}

export function rastgeleSec(liste, adet) {
  const secilen = new Set();
  while (secilen.size < Math.min(adet, liste.length)) {
    secilen.add(liste[Math.floor(Math.random() * liste.length)]);
  }
  return [...secilen];
}

export function yukBasladi() {
  console.log('yuk basladi');
}
