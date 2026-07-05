import { expect, test, type Page } from "@playwright/test";
import { TOKEN_MATERIAL_RE, SEEDED_MUG_ID, loginAs } from "./helpers";

type FetchResult = { readonly status: number; readonly body: string };
const CATALOG_RUN_ID = process.env.CATALOG_SECURITY_RUN_ID ?? Date.now().toString(36);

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
    sku: `SKU-${CATALOG_RUN_ID}-${label}`,
    name: `Live ${label} ${CATALOG_RUN_ID}`,
    price: 19.99,
    inventoryStatus: "IN_STOCK"
  });
}

function updateProductBody(label: string): string {
  return JSON.stringify({
    name: `Updated ${label} ${CATALOG_RUN_ID}`,
    price: 24.99,
    inventoryStatus: "LOW_STOCK"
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

  const anonUpdate = await apiFetch(page, `/api/catalog/products/${SEEDED_MUG_ID}`, {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: updateProductBody("anon-should-fail")
  });
  expect([401, 403]).toContain(anonUpdate.status);
  expect(anonUpdate.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-CATALOG-ANONYMOUS-READ-ONLY: authenticated non-merchant write denied at the scope gate", async ({
  page
}) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  // alice authenticates but is not a merchant, so her token lacks the catalog:write
  // scope. The write is denied at the scope gate (missing catalog:write), 403.
  await loginAs(page, "alice");
  const csrf = await csrfHeaders(page);

  const write = await apiFetch(page, "/api/catalog/products", {
    method: "POST",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: newProductBody("alice-should-fail")
  });
  expect(write.status).toBe(403);
  expect(write.body).not.toMatch(TOKEN_MATERIAL_RE);

  const update = await apiFetch(page, `/api/catalog/products/${SEEDED_MUG_ID}`, {
    method: "PUT",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: updateProductBody("alice-should-fail")
  });
  expect(update.status).toBe(403);
  expect(update.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-CATALOG-ANONYMOUS-READ-ONLY: merchant write succeeds with the catalog:write scope", async ({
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

  const update = await apiFetch(page, `/api/catalog/products/${mintedId}`, {
    method: "PUT",
    headers: { ...csrf, "Content-Type": "application/json" },
    body: updateProductBody("merchant-live-product")
  });
  expect(update.status).toBe(200);
  expect(update.body).not.toMatch(TOKEN_MATERIAL_RE);
  expect((JSON.parse(update.body) as { name?: string }).name).toContain("Updated merchant-live-product");
});
