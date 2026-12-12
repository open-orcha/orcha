# Orcha portal — React frontend

React 18 + TypeScript + Vite rewrite of the portal pages (strangler-fig plan:
`docs/orcha-portal-react-migration-plan.md`). The FastAPI backend is untouched;
this app consumes the same `/api` contract the vanilla pages use.

## This IS the portal

Since Phase 7 (see the plan doc) the FastAPI page routes (`/`, `/tasks`,
`/agents`, `/requests`, `/settings`, `/onboarding`) serve this app's built
shell from `../static/dist/` — BrowserRouter owns the paths client-side, so
every classic deep link (`/tasks?task=<id>`…) keeps its exact URL. The old
vanilla pages are deleted; `../static/styles.css` (the shared token layer)
and `../static/vendor/` (xterm) still ship as-is.

## Develop

```bash
npm install
npm run dev        # Vite dev server with HMR at the same clean page routes;
                   # proxies /api + /assets to a running portal
                   # (default http://localhost:8000, override ORCHA_PORTAL=)
npm test           # Vitest + @testing-library
npm run build      # typecheck + build → ../static/dist (commit the output:
                   # the template ships pre-built so image builds need no node)
```

After rebuilding, redeploy the portal image as usual (`docker compose build
portal && up -d` — the image bakes static files).

## `orcha update` builds for a source install

When the CLI runs from a source checkout, `orcha update` builds this app for
you whenever the files in this folder changed since its last build (it runs
`npm ci` first when `node_modules` is missing or older than
`package-lock.json`). That build does **not** touch `../static/dist`: it goes
to `../static/dist-local/`, which git ignores and no package includes. Each
build gets its own folder there (`dist-local/<build>/`, served at
`/assets/dist-local/<build>/`), and the file `dist-local/.orcha-build.json`
names the one in use. A new build is switched in with one step, and the two
builds before it are kept, so a portal page that is still open keeps working
and shows its "updated, reload" notice. The portal serves a local build only
while it is complete and was built on top of the `dist` bundle that is in the
checkout now; after a pull that brings another `dist`, the shipped one is
served until the next `orcha update`.

- Skip it with `orcha update --no-build` (or `ORCHA_UPDATE_NO_BUILD=1`).
- No Node.js, a failed `npm ci` or a failed build: `orcha update` prints a
  warning, keeps the previous screens and finishes.
- Two `orcha update` runs on one checkout at the same time (two projects that
  use the same source install) take turns: the second waits for the first,
  then finds the screens already built.
- To go back to the shipped bundle, delete `../static/dist-local/`.
- A release still ships `../static/dist`, so a change to the screens must
  still commit the output of `npm run build`.
