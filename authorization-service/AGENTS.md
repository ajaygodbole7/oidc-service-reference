# authorization-service agent notes

Read the root `../AGENTS.md`, `../PLAN.md`, and `../PROGRESS.md` first. This directory
owns the local SpiceDB authorization substrate, not an app service.

## Ownership

`authorization-service` contains the SpiceDB schema and seed relationships used by the
local harness. Java services reach this through `commerce-security-common` and a future
`SpiceDbAuthorizationClient` adapter; they do not read or mutate these files directly.

## Hard rules

- SpiceDB is the relationship (ReBAC) authority for the one genuinely relational case: store
  management (catalog writes). Cart and order ownership is intrinsic (server-set `owner_sub`,
  checked in the application service), so they are deliberately absent from this schema.
- Keep schema names aligned with `PLAN.md`: only `user` and `store`. Do not add `cart` or `order`
  definitions - that was the reverted design.
- Keep `store#manager` as the seeded relationship and `store#manage` as the checked
  permission. The single seed relationship is `store:main#manager@user:merchant`.
- Seed files are local/dev fixtures only. Do not add production tenancy, hierarchy, or
  migration machinery here until `PLAN.md` says so.
- Do not put tokens, cookies, secrets, or raw prompts in schema comments, seed files, or
  harness output.

## Local gates

From the repo root:

```sh
sh scripts/verify-spicedb-static.sh
docker compose config --quiet
```

The live schema-load and seed-apply gate is still part of the active authorization-substrate
slice and must be proven before that slice is accepted.
