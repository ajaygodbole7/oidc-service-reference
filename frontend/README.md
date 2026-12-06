# Frontend

React + TypeScript + Vite SPA. No OAuth/OIDC client library. The BFF
owns the flow.

## How auth works here

- Sign in is a top-level navigation to `/auth/login?return_to=<current route>`
  (a BFF endpoint). Every login and step-up link carries `return_to`.
- After Keycloak login, the browser lands back on that route with an
  `HttpOnly` session cookie set by the BFF.
- The SPA loads user identity from `/auth/me`.
- All API calls go to `/api/*` with `credentials: "include"`. Writes go
  through `callApi` in `src/auth.ts`, which adds the CSRF header.
- Sign out POSTs `/auth/logout` with the CSRF header, then performs a
  top-level navigation to the BFF-provided logout redirect.

The browser never holds an access, refresh, or ID token.

## Local Contract

- Dev server: `http://127.0.0.1:5173`
- Gateway target: `http://127.0.0.1:9080` (override with `VITE_AUTH_TARGET`
  and `VITE_API_TARGET`)
- Vite proxies `/auth` and `/api` to the APISIX gateway, so the session
  cookie is same-origin in dev.

## Commands

```bash
pnpm install
pnpm run dev
pnpm run build
pnpm run test                              # Vitest unit tests
pnpm run lint
pnpm run test:e2e                          # Playwright, tests/e2e/auth.spec.ts
sh ../scripts/e2e-auth.sh                  # Live SEC-NO-BROWSER-TOKENS proof (needs the stack)
sh ../scripts/verify-frontend.sh
```

## Harness Requirements

- `playwright.config.ts` stores traces and screenshots under the gitignored test-results directory.
- Fast lint/unit tests reject direct writes to `localStorage`,
  `sessionStorage`, `document.cookie`, and IndexedDB in SPA source.
- The authenticated Playwright proof is the authoritative runtime check that
  no token-shaped value appears in browser storage, `document.cookie`, or
  cookies visible through the browser context.
