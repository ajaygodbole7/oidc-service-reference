import { expect, test, type Page } from "@playwright/test";
import { APP_ORIGIN, SEEDED_MUG_ID, TOKEN_MATERIAL_RE, loginAs } from "./helpers";

type JsonResponse = {
  readonly url: string;
  readonly status: number;
  readonly body: string;
};

type FetchResult = {
  readonly status: number;
  readonly body: string;
  readonly authenticate: string | null;
};

// The seeded cart owned by alice (Flyway V1__create_carts.sql seeds 'alice-cart'; V2 sets its
// owner_sub to alice's token subject, her immutable Keycloak user id). Cart ownership is
// intrinsic (server-set owner_sub); a non-owner GET of this id must report 404 so ids cannot
// be enumerated. alice reading it with 200 proves the IdP subject flows end to end.
const ALICE_CART_ID = "alice-cart";

function loginAsAlice(page: Page): Promise<void> {
  return loginAs(page, "alice");
}

async function emptyTheCart(page: Page): Promise<void> {
  await page.goto("/cart");
  const anyRemove = page.getByRole("button", { name: /^remove/i });
  await expect(page.getByText("Your cart is empty").or(anyRemove.first())).toBeVisible({
    timeout: 15000
  });
  for (let i = 0; i < 12; i++) {
    const count = await anyRemove.count();
    if (count === 0) break;
    await anyRemove.first().click();
    await expect(anyRemove).toHaveCount(count - 1, { timeout: 10000 });
  }
  await expect(page.getByText("Your cart is empty")).toBeVisible();
}

function installSameOriginJsonCapture(page: Page): {
  readonly responses: readonly JsonResponse[];
} {
  const responses: JsonResponse[] = [];

  page.on("response", (response) => {
    const url = response.url();
    if (!url.startsWith(APP_ORIGIN)) return;
    if (!/json/i.test(response.headers()["content-type"] ?? "")) return;

    void response.text().then(
      (body) => {
        responses.push({ url, status: response.status(), body });
      },
      () => {
        responses.push({ url, status: response.status(), body: "" });
      }
    );
  });

  return { responses };
}

function joinedBodies(responses: readonly JsonResponse[]): string {
  return responses.map((response) => response.body).join("\n");
}

async function apiFetch(
  page: Page,
  path: string,
  init: RequestInit = {}
): Promise<FetchResult> {
  return page.evaluate(
    async ({ requestPath, requestInit }) => {
      const headers = {
        Accept: "application/json",
        ...(requestInit.headers ?? {})
      };
      const res = await fetch(requestPath, {
        credentials: "include",
        ...requestInit,
        headers
      });
      return {
        status: res.status,
        body: await res.text(),
        authenticate: res.headers.get("www-authenticate")
      };
    },
    { requestPath: path, requestInit: init }
  );
}

test("SEC-CART-OWNER-ISOLATION: owner reads her own cart; a non-owner requesting that cart id gets 404", async ({
  page
}) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  const capture = installSameOriginJsonCapture(page);

  // alice owns alice-cart: her current cart loads through APISIX (no token material leaks),
  // and a targeted GET of her own cart id succeeds.
  await loginAsAlice(page);
  await emptyTheCart(page);

  await expect
    .poll(
      () =>
        capture.responses.some(
          (response) => response.url === `${APP_ORIGIN}/api/cart` && response.status === 200
        ),
      { message: "expected /api/cart to return 200 through the gateway" }
    )
    .toBe(true);

  const ownerRead = await apiFetch(page, `/api/carts/${ALICE_CART_ID}`);
  expect(ownerRead.status).toBe(200);
  expect(ownerRead.body).not.toMatch(TOKEN_MATERIAL_RE);

  expect(joinedBodies(capture.responses)).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-CART-OWNER-ISOLATION: a different authenticated user requesting alice's cart id gets 404", async ({
  page
}) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  // admin is authenticated (valid session + cart:read scope) but is not the owner of
  // alice-cart. Intrinsic ownership reports 404 (not 403) so cart ids cannot be enumerated.
  await loginAs(page, "admin");

  const response = await apiFetch(page, `/api/carts/${ALICE_CART_ID}`);

  expect(response.status).toBe(404);
  expect(response.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-NON-COMMERCE-AUD: non-commerce audience is rejected before cart domain work", async ({
  page
}) => {
  test.skip(process.env.CART_SECURITY_SCENARIO !== "non-commerce-aud", "requires non-commerce-aud auth-service scenario");

  await loginAsAlice(page);

  const response = await apiFetch(page, "/api/cart");

  expect(response.status).toBe(401);
  expect(response.authenticate ?? "").toContain("invalid_token");
  expect(response.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-SPOOFED-IDENTITY-HEADERS: gateway strips browser-supplied identity headers", async ({
  page
}) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  await loginAsAlice(page);

  // Spoof another subject through browser-supplied identity headers. The gateway strips them
  // before injecting its own bearer, so the Resource Server still authorizes as alice and her
  // own cart loads (200). If the spoof had reached the RS as "admin", intrinsic ownership would
  // have reported 404 for alice-cart.
  const spoofed = await apiFetch(page, `/api/carts/${ALICE_CART_ID}`, {
    headers: {
      "X-User": "admin",
      "X-Forwarded-User": "admin",
      "X-Auth-Request-User": "admin",
      "X-Forwarded-Access-Token": "attacker-token"
    }
  });

  expect(spoofed.status).toBe(200);
  expect(spoofed.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-BROWSER-AUTHORIZATION-OVERWRITTEN: gateway overwrites browser bearer", async ({
  page
}) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");

  await loginAsAlice(page);

  // A browser-supplied Authorization bearer must not survive: the gateway strips it and injects
  // the session's own bearer. alice's own cart still loads as alice (200); the attacker bearer
  // is inert.
  const overwritten = await apiFetch(page, `/api/carts/${ALICE_CART_ID}`, {
    headers: {
      Authorization: "Bearer attacker.supplied.token"
    }
  });

  expect(overwritten.status).toBe(200);
  expect(overwritten.body).not.toMatch(TOKEN_MATERIAL_RE);
});

test("SEC-NO-RESOURCE-HIJACK: first add provisions a server-generated cart id owned by the caller", async ({
  page
}) => {
  test.skip(process.env.CART_SECURITY_SCENARIO !== "dynamic-ownership", "requires reset cart-service and default cart scopes");

  await loginAs(page, "admin");
  const csrf = await page.evaluate(() => {
    const cookie = document.cookie
      .split(";")
      .map((part) => part.trim())
      .find((part) => part.startsWith("XSRF-TOKEN="));
    return cookie ? decodeURIComponent(cookie.slice("XSRF-TOKEN=".length)) : "";
  });
  expect(csrf, "XSRF-TOKEN cookie must be visible to the SPA for unsafe calls").not.toBe("");
  const csrfHeaders = { "X-XSRF-TOKEN": csrf };

  // Add a real seeded product. The client cannot choose the cart id (there is no cartId field) and
  // cannot choose the price (there is no unitPrice field — the server resolves it from the catalog);
  // the server mints its own TSID cart id with owner_sub set to the authenticated caller only.
  const create = await apiFetch(page, "/api/cart/items", {
    method: "POST",
    headers: { ...csrfHeaders, "Content-Type": "application/json" },
    body: JSON.stringify({
      productId: SEEDED_MUG_ID,
      quantity: 1
    })
  });
  expect(create.status).toBe(201);
  expect(create.body).not.toMatch(TOKEN_MATERIAL_RE);

  const created = JSON.parse(create.body) as { id?: unknown };
  expect(typeof created.id).toBe("string");
  // The cart id is a server-minted TSID, distinct from the product id the client supplied.
  expect(created.id).not.toBe(SEEDED_MUG_ID);

  const current = await apiFetch(page, "/api/cart");
  expect(current.status).toBe(200);
  expect(current.body).toContain(String(created.id));
  expect(current.body).not.toMatch(TOKEN_MATERIAL_RE);
});
