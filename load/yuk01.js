import http from 'k6/http';
import { fail, sleep } from 'k6';
import { Counter } from 'k6/metrics';

const API = `${__ENV.BASE_URL || 'http://localhost:8080'}/api/v1`;
const N = Number(__ENV.VUS || 1000);
const HAZIRLIK_MS = Number(__ENV.HAZIRLIK_SN || 90) * 1000;
const kazanan = new Counter('kazanan');
const kaybeden = new Counter('kaybeden');

http.setResponseCallback(http.expectedStatuses(200, 201, 409));

export const options = {
  noConnectionReuse: true,
  scenarios: {
    ayni_koltuk: { executor: 'per-vu-iterations', vus: N, iterations: 1, maxDuration: '5m' },
  },
  thresholds: {
    kazanan: ['count==1'],
    kaybeden: [`count==${N - 1}`],
    http_req_failed: ['rate==0'],
  },
};

function istek(method, path, body, token) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  return http.request(method, API + path, body ? JSON.stringify(body) : null, { headers });
}

function hazirlik(method, path, body, token) {
  const r = istek(method, path, body, token);
  if (r.status >= 400) fail(`${method} ${path} -> ${r.status} ${r.body}`);
  return r.json();
}

export function setup() {
  const gun = 86400000, now = Date.now(), iso = (ms) => new Date(ms).toISOString();
  const admin = hazirlik('POST', '/auth/login', { email: __ENV.ADMIN_EMAIL, password: __ENV.ADMIN_PASSWORD }).accessToken;
  const event = hazirlik('POST', '/admin/events', { name: `YUK-01 ${iso(now)}`, venueName: 'Salon', maxSeatsPerUser: 6,
    startsAt: iso(now + 30 * gun), salesOpenAt: iso(now - gun), salesCloseAt: iso(now + 29 * gun) }, admin).eventId;
  hazirlik('POST', `/admin/events/${event}/seats`,
    { seats: [{ section: 'A', row: '1', number: 1, priceMinor: 10000, blocked: false }] }, admin);
  hazirlik('POST', `/admin/events/${event}/publish`, null, admin);
  const seat = hazirlik('GET', `/events/${event}/seats`).seats[0].id;
  return { event, seat, kosu: now, baslangic: Date.now() + HAZIRLIK_MS };
}

export default function (d) {
  const kisi = { email: `yuk01-${d.kosu}-${__VU}@test.local`, password: 'parola-12345' };
  sleep((__VU / N) * (HAZIRLIK_MS / 1000) * 0.6);
  hazirlik('POST', '/auth/register', kisi);
  const token = hazirlik('POST', '/auth/login', kisi).accessToken;
  sleep(Math.max(0, d.baslangic - Date.now()) / 1000);
  const r = istek('POST', `/events/${d.event}/holds`, { seatIds: [d.seat] }, token);
  if (r.status === 201) kazanan.add(1);
  if (r.status === 409 && ['SEAT_CONTENDED', 'SEAT_UNAVAILABLE'].includes(r.json('code'))) kaybeden.add(1);
}
