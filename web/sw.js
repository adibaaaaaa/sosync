// SOSync service worker: installable app, offline shell (so the 999 fallback always
// opens), and push notifications that wake the phone for new emergencies.
const VERSION = 'sosync-v2';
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
  // Only our own files: API calls, map tiles, fonts and CDN scripts go straight to the network.
  if (e.request.method !== 'GET' || url.origin !== location.origin || url.pathname.startsWith('/api/')) return;
  // Network first so updates show immediately; fall back to cache when offline.
  e.respondWith(
    fetch(e.request)
      .then((res) => {
        if (res.ok) {
          const copy = res.clone();
          caches.open(VERSION).then((c) => c.put(e.request, copy));
        }
        return res;
      })
      .catch(() => caches.match(e.request).then((r) => r || caches.match('/app'))),
  );
});

// ------------------------------------------------------------------ push
self.addEventListener('push', (e) => {
  let d = {};
  try { d = e.data ? e.data.json() : {}; } catch { d = { title: 'SOSync', body: e.data?.text() }; }
  e.waitUntil(self.registration.showNotification(d.title || 'SOSync', {
    body: d.body || '',
    icon: '/icons/icon-192.png',
    badge: '/icons/icon-192.png',
    tag: d.tag || 'sosync',
    renotify: true,
    requireInteraction: !!d.urgent,
    vibrate: d.urgent ? [300, 120, 300, 120, 600] : [200],
    data: { url: d.url || '/' },
  }));
});

self.addEventListener('notificationclick', (e) => {
  e.notification.close();
  const target = new URL(e.notification.data?.url || '/', location.origin).href;
  e.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((wins) => {
    for (const w of wins) {
      if (new URL(w.url).pathname === new URL(target).pathname) { w.navigate(target); return w.focus(); }
    }
    return self.clients.openWindow(target);
  }));
});
