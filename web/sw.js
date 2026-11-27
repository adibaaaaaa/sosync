// SOSync service worker: makes the app installable and keeps the shell (and the
// 999 fallback) working without a connection. API calls always go to the network.
const VERSION = 'sosync-v1';
const SHELL = [
  '/app', '/login', '/', '/css/base.css', '/css/app.css', '/css/site.css', '/js/core.js', '/js/app.js',
  '/manifest.webmanifest', '/icons/icon.svg', '/icons/icon-192.png',
  '/audio/red.mp3', '/audio/fire.mp3', '/audio/accident.mp3', '/audio/crime.mp3', '/audio/earthquake.mp3',
];

self.addEventListener('install', (e) => {
  e.waitUntil(caches.open(VERSION).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (e) => {
  e.waitUntil(caches.keys().then((keys) => Promise.all(keys.filter((k) => k !== VERSION).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.pathname.startsWith('/api/')) return;
  // Network first so updates show immediately; fall back to cache offline.
  e.respondWith(
    fetch(e.request)
      .then((res) => {
        if (res.ok && (url.origin === location.origin || url.hostname.endsWith('cdnjs.cloudflare.com'))) {
          const copy = res.clone();
          caches.open(VERSION).then((c) => c.put(e.request, copy));
        }
        return res;
      })
      .catch(() => caches.match(e.request).then((r) => r || caches.match('/app'))),
  );
});
