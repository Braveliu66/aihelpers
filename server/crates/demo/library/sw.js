// Cache the static shell only. Bump the version when changing the shell format.
const prefix = "wxd-library-shell-";
const version = prefix + "1";
const shell = ["/library/", "/library/library.css", "/library/library.js"];

self.addEventListener("install", event => {
    event.waitUntil((async () => {
        const cache = await caches.open(version);
        await cache.addAll(shell.map(path => new Request(path, { cache: "reload", redirect: "error" })));
        await self.skipWaiting();
    })());
});

self.addEventListener("activate", event => {
    event.waitUntil((async () => {
        for (const name of await caches.keys()) {
            if (name.startsWith(prefix) && name !== version) await caches.delete(name);
        }
        await self.clients.claim();
    })());
});

self.addEventListener("fetch", event => {
    const request = event.request;
    const url = new URL(request.url);
    if (request.method !== "GET" || url.origin !== location.origin ||
        url.search || !shell.includes(url.pathname) || request.headers.has("Authorization")) return;
    event.respondWith((async () => {
        const cache = await caches.open(version);
        try {
            const response = await fetch(request, { cache: "no-cache" });
            if (response.ok && !response.redirected) {
                await cache.put(request, response.clone()).catch(() => {});
            }
            return response;
        } catch {
            return await cache.match(request) || Response.error();
        }
    })());
});
