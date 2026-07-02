import { expect, test, type Page } from "@playwright/test";
import { TOKEN_MATERIAL_RE, SEEDED_MUG_ID, loginAs } from "./helpers";

type FetchResult = { readonly status: number; readonly body: string };

async function csrfHeaders(page: Page): Promise<Record<string, string>> {
  const csrf = await page.evaluate(() => {
    const cookie = document.cookie
      .split(";")
      .map((part) => part.trim())
      .find((part) => part.startsWith("XSRF-TOKEN="));
    return cookie ? decodeURIComponent(cookie.slice("XSRF-TOKEN=".length)) : "";
  });
  expect(csrf, "XSRF-TOKEN cookie must be visible to the SPA for unsafe calls").not.toBe("");
  return { "X-XSRF-TOKEN": csrf };
}

async function apiFetch(page: Page, path: string, init: RequestInit = {}): Promise<FetchResult> {
  return page.evaluate(
    async ({ requestPath, requestInit }) => {
      const headers = { Accept: "application/json", ...(requestInit.headers ?? {}) };
      const res = await fetch(requestPath, { credentials: "include", ...requestInit, headers });
      return { status: res.status, body: await res.text() };
    },
    { requestPath: path, requestInit: init }
  );
}

// The catalog POST no longer accepts a client-supplied product id; the server mints
// the TSID and returns it in the response. `label` only seeds the sku/name.
function newProductBody(label: string): string {
  return JSON.stringify({
    sku: `SKU-${label}`,
    name: `Live ${label}`,
    price: 19.99,
    inventoryStatus: "IN_STOCK"
  });
}

// Each test runs in a fresh browser context (clean cookies), so the per-test login
// is not reused across the anonymous / non-merchant / merchant cases (avoids Keycloak
// SSO carrying one identity into the next). The full-stack gate forces one worker.

test("SEC-CATALOG-ANONYMOUS-READ-ONLY: anonymous can read but cannot write", async ({ page }) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  await page.goto("/");

  const list = await apiFetch(page, "/api/catalog/products");
  expect(list.status).toBe(200);
  expect(list.body).not.toMatch(TOKEN_MATERIAL_RE);

  const detail = await apiFetch(page, `/api/catalog/products/${SEEDED_MUG_ID}`);
  expect(detail.status).toBe(200);
  expect(detail.body).not.toMatch(TOKEN_MATERIAL_RE);

  const anonWrite = await apiFetch(page, "/api/catalog/products", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: newProductBody("anon-should-fail")
  });
  expect([401, 403]).toContain(anonWrite.status);
  expect(anonWrite.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-CATALOG-ANONYMOUS-READ-ONLY: authenticated non-merchant write denied by the resource gate", async ({
  page
}) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  // alice carries the catalog:write scope (gate 3) but has no store:main#manage
  // relationship in SpiceDB, so gate 4 must deny the write.
  await loginAs(page, "alice");
  const csrf = await csrfHeaders(page);

  const write = await apiFetch(page, "/api/catalog/products", {
    method: "POST",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: newProductBody("alice-should-fail")
  });
  expect(write.status).toBe(403);
  expect(write.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-CATALOG-ANONYMOUS-READ-ONLY: merchant write succeeds with scope + store:main#manage", async ({
  page
}) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  await loginAs(page, "merchant");
  const csrf = await csrfHeaders(page);

  const write = await apiFetch(page, "/api/catalog/products", {
    method: "POST",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: newProductBody("merchant-live-product")
  });
  expect(write.status).toBe(201);
  expect(write.body).not.toMatch(TOKEN_MATERIAL_RE);

  // The server mints the product id; capture it from the create response.
  const mintedId = (JSON.parse(write.body) as { id?: string }).id;
  expect(typeof mintedId).toBe("string");

  // the newly created product is now anonymously readable through the catalog
  const created = await apiFetch(page, `/api/catalog/products/${mintedId}`);
  expect(created.status).toBe(200);
  expect(created.body).not.toMatch(TOKEN_MATERIAL_RE);
});

// The two ReBAC gate-4 proofs below relocated here from the old cart battery, because
// SpiceDB now governs ONLY catalog store management. The infra manipulation (stopping
// SpiceDB, deleting/restoring the store:main#manager relationship over the SpiceDB HTTP
// API) is driven by the bash harness, which then runs the matching scenario here; the
// browser only issues the merchant write and asserts how gate 4 fails/recovers.

test("SEC-SPICEDB-UNAVAILABLE: a catalog write fails closed when SpiceDB is unavailable", async ({
  page
}) => {
  test.skip(
    process.env.CATALOG_SECURITY_SCENARIO !== "spicedb-unavailable",
    "requires SpiceDB stopped by the live harness"
  );

  await loginAs(page, "merchant");
  const csrf = await csrfHeaders(page);

  // SpiceDB is down, so the resource gate cannot reach the authority. The write must deny
  // by default (fail-closed), never proceed on a missing decision. The application service
  // maps the unavailable authority to a denial (403 Forbidden) whose body carries the
  // "authorization unavailable" reason; the product is not created.
  const write = await apiFetch(page, "/api/catalog/products", {
    method: "POST",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: newProductBody("spicedb-unavailable-should-fail")
  });
  expect(write.status).toBe(403);
  expect(write.body).toContain("authorization unavailable");
  expect(write.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-RELATIONSHIP-REMOVAL-IMMEDIATE: removing store:main#manager denies the very next merchant write", async ({
  page
}) => {
  test.skip(
    process.env.CATALOG_SECURITY_SCENARIO !== "relationship-removed",
    "requires the harness to have deleted store:main#manager@user:merchant"
  );

  await loginAs(page, "merchant");
  const csrf = await csrfHeaders(page);

  // The harness deleted the merchant's store manager relationship immediately before this
  // case. Because the resource check runs fully_consistent, the revocation takes effect on
  // the very next request: the merchant still carries catalog:write (gate 3) but no longer
  // manages the store (gate 4), so the write is denied 403 with no product created.
  const write = await apiFetch(page, "/api/catalog/products", {
    method: "POST",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: newProductBody("relationship-removed-should-fail")
  });
  expect(write.status).toBe(403);
  expect(write.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-RELATIONSHIP-REMOVAL-IMMEDIATE: restoring store:main#manager lets the merchant write again", async ({
  page
}) => {
  test.skip(
    process.env.CATALOG_SECURITY_SCENARIO !== "relationship-restored",
    "requires the harness to have re-written store:main#manager@user:merchant"
  );

  await loginAs(page, "merchant");
  const csrf = await csrfHeaders(page);

  // The harness re-wrote the store manager relationship (OPERATION_TOUCH). With gate 4
  // satisfied again, the merchant write succeeds (201) — proving the removal above was the
  // relationship, not a stuck deny.
  const write = await apiFetch(page, "/api/catalog/products", {
    method: "POST",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: newProductBody("relationship-restored-should-pass")
  });
  expect(write.status).toBe(201);
  expect(write.body).not.toMatch(TOKEN_MATERIAL_RE);
});
