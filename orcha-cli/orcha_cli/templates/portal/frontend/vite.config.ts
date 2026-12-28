import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

// Build lands in ../static/dist so the EXISTING FastAPI /assets mount
// (main.py: app.mount("/assets", StaticFiles(static/))) serves the bundle at
// /assets/dist/* with zero backend changes — the strangler-fig seam of the
// React migration (docs/orcha-portal-react-migration-plan.md).
// dev-only: serve the SPA shell at the portal's clean page routes, mirroring
// the FastAPI page routes (main.py) so BrowserRouter URLs work under `npm run dev`.
// Keep in sync with portal_backend/dashboard_routes.py (+ main.py /onboarding,
// device_token_routes.py /auth/device). GAP-09: the dev list used to omit
// several served routes; V2 adds /needs and /activity.
export const PAGE_ROUTES = [
  "/", "/tasks", "/agents", "/requests", "/settings", "/onboarding",
  "/projects", "/code", "/metrics", "/github", "/members", "/auth/device",
  "/workflows", "/workflows/new", "/workflows/:workflowId",
  "/needs", "/activity", "/org", "/routines", "/qa",
];
// The portal answers only its own address (portal_backend/local_door.py), so the dev server
// asks with the portal's Host and Origin instead of its own.
const portalUrl = process.env.ORCHA_PORTAL || "http://localhost:8000";
const portalProxy = { target: portalUrl, changeOrigin: true, headers: { origin: new URL(portalUrl).origin } };

const pageRoutesPlugin = () => ({
  name: "orcha-page-routes",
  configureServer(server: { middlewares: { use: (fn: (req: { url?: string }, res: unknown, next: () => void) => void) => void } }) {
    server.middlewares.use((req, _res, next) => {
      const [path, q] = (req.url || "").split("?");
      if (PAGE_ROUTES.includes(path) || /^\/workflows\/[^/]+$/.test(path)) req.url = "/assets/dist/index.html" + (q ? "?" + q : "");
      next();
    });
  },
});

// Inject the shared stylesheet as a render-blocking <link> into the BUILT
// shell. It must bypass Vite's base-prefixing (which is why main.tsx used
// runtime injection), so we string-insert post-transform.
// D6: preload the latin Inter file at the SAME URL static/styles/v2-tokens.css
// @font-face uses. Injected post-transform (like styles.css) so Vite dev never
// rebases it under /assets/dist/ (that made dev download the font twice).
export const FONT_PRELOAD =
  '<link rel="preload" href="/assets/fonts/inter-var-opsz-latin.woff2" as="font" type="font/woff2" crossorigin />';

// Favicons + the PWA manifest (Embodent icons) live in static/ (served at /assets/*). Injected post-transform for
// the same reason: a <link href="/assets/..."> in index.html is rebased under
// /assets/dist/ by Vite dev, where it 404s to the SPA shell.
export const FAVICON_LINKS = [
  '<link rel="icon" href="/assets/favicon.ico" sizes="48x48" />',
  '<link rel="icon" type="image/svg+xml" href="/assets/favicon.svg" />',
  '<link rel="apple-touch-icon" href="/assets/apple-touch-icon.png" />',
  '<link rel="manifest" href="/assets/manifest.json" />',
];

const sharedCssPlugin = () => ({
  name: "orcha-shared-css",
  transformIndexHtml: {
    order: "post" as const,
    handler(html: string) {
      return html.replace(
        "</head>",
        FAVICON_LINKS.map((l) => "  " + l + "\n").join("") +
          "  " + FONT_PRELOAD + '\n  <link rel="stylesheet" href="/assets/styles.css" />\n  </head>',
      );
    },
  },
});

// `orcha update` on a source install builds into a git-ignored folder next to the
// shipped bundle (static/dist-local, served at /assets/dist-local/*) and sets both
// variables (orcha_cli/cli_portal_build.py). Without them the build is the shipped one.
const OUT_DIR = process.env.ORCHA_PORTAL_OUT_DIR || "../static/dist";
const BASE = process.env.ORCHA_PORTAL_BASE || "/assets/dist/";

export default defineConfig({
  plugins: [react(), pageRoutesPlugin(), sharedCssPlugin()],
  base: BASE,
  build: {
    outDir: OUT_DIR,
    emptyOutDir: true,
  },
  server: {
    // dev-mode convenience: proxy API/SSE + the shared stylesheet to a locally
    // running portal (override with ORCHA_PORTAL=http://host:port). /assets/dist
    // is excluded — that's this app's own build output.
    proxy: {
      "/openapi.json": portalProxy,
      // ws: dictation streams audio over a WebSocket (/api/containers/{cid}/voice/stream)
      "/api": { ...portalProxy, ws: true },
      "^/assets/(?!dist/)": portalProxy,
    },
  },
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
