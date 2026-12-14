/**
 * Prueba de carga local (Fase 10), sin dependencias: node perf/load-test.mjs
 * Variables: API (http://127.0.0.1:8085), USERS (20 conexiones concurrentes), SECONDS (20),
 *            EMAIL y PASSWORD de una cuenta demo para los endpoints con sesion (opcional).
 * Solo hace lecturas (busqueda, ficha, catalogo, disponibilidad, mis citas): no crea datos.
 * Mide latencia p50/p95/p99 y errores por endpoint. Correr solo contra tu entorno local o uno de pruebas.
 */
const API = process.env.API ?? 'http://127.0.0.1:8085';
const USERS = Number(process.env.USERS ?? 20);
const SECONDS = Number(process.env.SECONDS ?? 20);

async function json(path, token) {
  const res = await fetch(API + path, { headers: { Accept: 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) } });
  if (!res.ok) throw new Error(`${path} -> ${res.status}`);
  return res.json();
}

const branches = (await json('/api/v1/public/search/branches?q=')).items;
if (!branches.length) throw new Error('No hay sedes: levanta el entorno con datos demo.');
const catalogs = await Promise.all(branches.map((b) => json(`/api/v1/public/branches/${b.id}/catalog`).then((c) => ({ b, c }))));
const bookable = catalogs.filter((x) => x.c.length);
let token = null;
if (process.env.EMAIL && process.env.PASSWORD) {
  const r = await fetch(API + '/api/v1/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Client-Type': 'mobile' },
    body: JSON.stringify({ email: process.env.EMAIL, password: process.env.PASSWORD }) });
  token = r.ok ? (await r.json()).accessToken : null;
}
const day = new Date(Date.now() + 3 * 86400000).toISOString().substring(0, 10);
const pick = (a) => a[Math.floor(Math.random() * a.length)];

const scenarios = {
  'buscar sedes': () => `/api/v1/public/search/branches?q=${pick(['', 'corte', 'spa', 'uñas'])}`,
  'buscar profesionales': () => '/api/v1/public/search/professionals?q=',
  'ficha de sede': () => `/api/v1/public/branches/${pick(branches).id}`,
  'catalogo': () => `/api/v1/public/branches/${pick(branches).id}/catalog`,
  'disponibilidad': () => { const x = pick(bookable); return `/api/v1/public/branches/${x.b.id}/availability?serviceId=${x.c[0].serviceId}&date=${day}`; },
  ...(token ? { 'mis citas (con sesion)': () => '/api/v1/me/appointments' } : {}),
};

const stats = Object.fromEntries(Object.keys(scenarios).map((k) => [k, { lat: [], errors: 0 }]));
const end = Date.now() + SECONDS * 1000;
async function worker() {
  const names = Object.keys(scenarios);
  while (Date.now() < end) {
    const name = pick(names);
    const t0 = performance.now();
    try {
      const res = await fetch(API + scenarios[name](), { headers: { Accept: 'application/json', ...(token && name.includes('sesion') ? { Authorization: `Bearer ${token}` } : {}) } });
      await res.arrayBuffer();
      if (!res.ok) stats[name].errors++;
    } catch {
      stats[name].errors++;
    }
    stats[name].lat.push(performance.now() - t0);
  }
}
await Promise.all(Array.from({ length: USERS }, worker));

const pct = (a, p) => (a.length ? a.sort((x, y) => x - y)[Math.min(a.length - 1, Math.floor((p / 100) * a.length))] : 0);
let total = 0;
console.log(`Carga: ${USERS} conexiones durante ${SECONDS}s contra ${API}`);
console.log('endpoint'.padEnd(26), 'peticiones', '  p50 ms', '  p95 ms', '  p99 ms', 'errores');
for (const [name, s] of Object.entries(stats)) {
  total += s.lat.length;
  console.log(name.padEnd(26), String(s.lat.length).padStart(10), pct(s.lat, 50).toFixed(0).padStart(8),
    pct(s.lat, 95).toFixed(0).padStart(8), pct(s.lat, 99).toFixed(0).padStart(8), String(s.errors).padStart(7));
}
console.log(`Total: ${total} peticiones, ${(total / SECONDS).toFixed(0)} por segundo.`);
