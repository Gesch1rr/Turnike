import exec from 'k6/execution';
import { fail } from 'k6';
import {
  adminGirisi, etkinlikAc, hesap, israrliIstek, koltukKimlikleri, ozetYaz,
} from '../load/ortak.js';

const SIPARIS = Number(__ENV.SIPARIS);
const HESAP_BASI = Number(__ENV.HESAP_BASI);

export const options = {
  scenarios: {
    odenmis_siparis: {
      executor: 'shared-iterations', vus: Math.min(50, SIPARIS), iterations: SIPARIS, maxDuration: '15m',
    },
  },
  setupTimeout: '2m',
};

export { ozetYaz as handleSummary };

export function setup() {
  const id = etkinlikAc(adminGirisi(), __ENV.ETKINLIK_ADI, 5000);
  return { id, koltuklar: koltukKimlikleri(id) };
}

function olustur(ad, yol, govde, secenek) {
  const r = israrliIstek(ad, 'POST', yol, { govde, beklenen: ['201'], ...secenek });
  if (r.status !== 201) fail(`${ad} -> ${r.status} ${r.body}`);
  return r.json();
}

export default function ({ id, koltuklar }) {
  const sira = exec.scenario.iterationInTest;
  const token = hesap(HESAP_BASI + sira + 1);
  const { holdId } = olustur('rezervasyon', `/events/${id}/holds`, { seatIds: [koltuklar[sira]] }, { token });
  const { orderId } = olustur('siparis', '/orders', { holdId }, { token });
  olustur('odeme', `/orders/${orderId}/payments`, { cardToken: __ENV.KART }, { token, anahtar: orderId });
}
