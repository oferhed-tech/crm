// Minimal service worker: lets Chrome install the CRM as an app. Always loads the newest version from the network.
self.addEventListener('install', e => self.skipWaiting());
self.addEventListener('activate', e => e.waitUntil(self.clients.claim()));
self.addEventListener('fetch', () => {});
