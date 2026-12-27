// VERSION and FILES are supplied by the production build.
const prefix = 'sso-profiler:' + self.registration.scope + ':';
const cacheName = prefix + VERSION;
const assets = new Set(FILES.map((name) => new URL(name, self.registration.scope).href));

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(cacheName).then((cache) => cache.addAll([...assets])));
});
self.addEventListener('activate', (event) => {
  event.waitUntil(
    (async () => {
      const names = await caches.keys();
      await Promise.all(
        names.filter((k) => k.startsWith(prefix) && k !== cacheName).map((k) => caches.delete(k)),
      );
      await self.clients.claim();
    })(),
  );
});
self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (req.mode === 'navigate') {
    url.search = '';
    url.hash = '';
  }
  const path = url.href === self.registration.scope ? new URL('index.html', url).href : url.href;
  if (!assets.has(path)) return;
  event.respondWith(
    caches.open(cacheName).then(async (cache) => (await cache.match(path)) ?? fetch(req)),
  );
});
