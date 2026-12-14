
const CACHE_NAME = "unicloud-app-v4";
const APP_SHELL = [
  "/",
  "/index.html",
  "/manifest.webmanifest",
  "/favicon.svg",
];

self.addEventListener("install", (event) => {
  event.waitUntil(
    (async () => {
      const cache = await caches.open(CACHE_NAME);

      // Кешира основните файлове.
      await cache.addAll(APP_SHELL);

      // Зарежда index.html и открива актуалните Vite assets.
      const response = await fetch("/index.html");
      const html = await response.text();

      const assets = [
        ...html.matchAll(/(?:src|href)="([^"]+\/assets\/[^"]+)"/g),
      ].map((match) => match[1]);

      // Кешира JS и CSS файловете.
      await Promise.all(
        assets.map(async (asset) => {
          try {
            await cache.add(asset);
          } catch (error) {
            console.warn("Неуспешно кеширане:", asset, error);
          }
        })
      );
    })()
  );

  self.skipWaiting();
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches.keys().then((keys) =>
      Promise.all(
        keys
          .filter((key) => key.startsWith("unicloud-app-") && key !== CACHE_NAME)
          .map((key) => caches.delete(key))
      )
    )
  );

  self.clients.claim();
});

self.addEventListener("fetch", (event) => {
  const request = event.request;

  if (request.method !== "GET") return;

  const url = new URL(request.url);

  if (url.origin !== self.location.origin) return;
  if (url.pathname.startsWith("/api/")) return;
  if (/^\/materials\/[^/]+\/(file|download-url)$/.test(url.pathname)) {
    return;
  }

  if (request.mode === "navigate") {
    event.respondWith(
      fetch(request).catch(async () => {
        return (
          await caches.match("/index.html") ||
          new Response("UniCloud е недостъпен офлайн.", { status: 503 })
        );
      })
    );
    return;
  }

  const isStaticAsset =
    url.pathname.startsWith("/assets/") ||
    url.pathname.endsWith(".svg") ||
    url.pathname.endsWith(".css") ||
    url.pathname.endsWith(".js") ||
    url.pathname.endsWith(".webmanifest");

  if (!isStaticAsset) return;

  event.respondWith(
    caches.match(request).then(async (cached) => {
      if (cached) return cached;

      try {
        const response = await fetch(request);
        if (response.ok) {
          const cache = await caches.open(CACHE_NAME);
          await cache.put(request, response.clone());
        }
        return response;
      } catch {
        return new Response("", { status: 503 });
      }
    })
  );
});
