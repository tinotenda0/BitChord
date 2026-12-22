import { QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router';
import { queryClient } from '@/lib/queryClient';
import { routes } from '@/routes';
import '@/styles/global.css';

// Fork: a tab opened before a deploy still asks for the page files of the build it
// loaded, which the deploy removed: Pages answers with index.html and the page fails
// with "Failed to fetch dynamically imported module". Reload onto the new build
// instead, once: a second failure within a few seconds is a real one, and shows.
window.addEventListener('vite:preloadError', (event) => {
  const key = 'marble.staleChunkReloadAt';
  const last = Number(sessionStorage.getItem(key) ?? 0);
  if (Date.now() - last < 10_000) return;
  sessionStorage.setItem(key, String(Date.now()));
  event.preventDefault();
  window.location.reload();
});

// Fork: the service worker makes the site installable as an app (public/sw.js caches nothing).
// Production over https only: not the dev server, not the desktop shell.
if (import.meta.env.PROD && location.protocol === 'https:' && 'serviceWorker' in navigator) {
  window.addEventListener('load', () => void navigator.serviceWorker.register('/sw.js').catch(() => {}));
}

const router = createBrowserRouter(routes);

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
);
