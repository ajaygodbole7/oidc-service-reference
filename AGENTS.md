# AGENTS.md — oidc-service-reference

A teaching reference: OIDC/OAuth 2.1 BFF security as platform behavior under a small commerce app.
The rules that can be checked are checked. `scripts/verify-all.sh` runs the static gates and unit
suites; `scripts/verify-live-all.sh` runs the live security cases against the stack. If a gate and
a doc disagree, the gate wins and you fix the doc.

## Framing
- The repo is the teaching. It is not a developer-experience product or an attack lab. The
  adversarial tests are verification, not the headline.
- Lead with the business app. Security stays underneath, never in the UI.
- One authorization decision point, two homes for a fact: coarse capability lives in the token
  (IdP group membership, read from a configurable claim path); ownership is a server-set `owner_sub`
  checked in the application service, and a non-owner gets 404.

## Locked decisions (change only with the human)
- No relationship or authorization engine. No per-hop token exchange, no `resource` parameter at
  resolve. RFC 8693 is documented future work.
- Payment authorizes the caller (client credentials) and treats `userSub` as data.
- Shared modules stay small; they are not frameworks.
- Production infrastructure (mesh, mTLS, Kubernetes, HA) is documented in
  `docs/production-hardening.md`, not built.
- Version upgrades are their own verified change. On a Spring Security or Nimbus bump, re-check
  `azp` and `typ` handling.

## How to work
- Red, then green, then a live run you watched. A unit pass or a read-through is not done.
- New security behavior gets a stable check id (`SEC-*`, `ARCH-*`, `HARNESS-*`) with bounded evidence.
- A new endpoint gets rows in `tests/security/access-matrix.tsv`. Decide the expected result from
  policy, not from what the code returns.
- When a rule keeps getting broken, add a gate. Do not add more prose here.
- Subagents get an explicit write scope and do not change shared contracts (commerce-security-common,
  the realm, gateway routes, check ids) without the orchestrator.
- Commit locally when the change is verified: plain message, what changed and which gates passed,
  no AI attribution trailer. Then run `scripts/down.sh`. Never push unless the human asks.

## Host
- APISIX can take minutes to bind on a cold start. Bring the stack up once and run against it.
- In Claude Code, `rg` is a shell shim that `sh` scripts cannot see. Gates use `grep` and `git grep`.
