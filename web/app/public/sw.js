// Fork: the service worker that makes the web player installable (a PWA).
// It caches nothing and answers no requests: every page and stream still comes
// from the network, so a deploy is never hidden behind an old cached copy.
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));
