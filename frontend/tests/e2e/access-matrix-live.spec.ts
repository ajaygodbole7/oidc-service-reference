import { execFileSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { expect, request, test, type APIRequestContext, type BrowserContext } from "@playwright/test";
import { APP_ORIGIN, SEEDED_MUG_ID, TOKEN_MATERIAL_RE, loginAs } from "./helpers";

// SEC-ACCESS-MATRIX: every row of tests/security/access-matrix.tsv, run live. The expected value
// in each row comes from the documented policy; this runner only executes it and reports.
// Evidence is bounded: surface, caller, expected, actual. No tokens, cookies, or bodies print.

const ROOT = resolve(import.meta.dirname, "../../..");
const MATRIX = resolve(ROOT, "tests/security/access-matrix.tsv");
const ALICE_SUB = "a11ce000-0000-4000-8000-000000000001";
const ISSUER = "http://localhost:8080/realms/oidc-service-reference";
const TOKEN_URL = "http://keycloak:8080/realms/oidc-service-reference/protocol/openid-connect/token";
const PROBE_SECRET =
  process.env.PAYMENT_PROBE_SECRET ?? "LOCAL_DEV_PAYMENT_PROBE_SECRET__CHANGE_BEFORE_DEPLOY";
const RUN = Date.now().toString(36);

type Row = {
  readonly surface: string;
  readonly via: string;
  readonly path: string;
  readonly caller: string;
  readonly expect: string;
  readonly why: string;
};

type Outcome = { readonly status: string; readonly body: string };

function readMatrix(): Row[] {
  return readFileSync(MATRIX, "utf8")
    .split("\n")
    .filter((line) => line.trim() !== "" && !line.startsWith("#"))
    .map((line) => {
      const [surface, via, path, caller, expect, why, ...extra] = line.split("|");
      if (why === undefined || extra.length > 0) throw new Error(`access-matrix row must have 6 fields: ${line}`);
      return { surface: surface!, via: via!, path: path!, caller: caller!, expect: expect!, why };
    });
}

// Request bodies are valid for their endpoint, so a denial can only come from the security
// gates and never from input validation running first.
function bodyFor(method: string, template: string): { contentType: string; body: string } | null {
  const json = (value: unknown) => ({ contentType: "application/json", body: JSON.stringify(value) });
  switch (`${method} ${template}`) {
    case "POST /api/cart/items":
      return json({ productId: SEEDED_MUG_ID, quantity: 1 });
    case "POST /api/catalog/products":
      return json({ sku: `SKU-MATRIX-${RUN}`, name: "Matrix probe", price: 1.0, inventoryStatus: "IN_STOCK" });
    case "PUT /api/catalog/products/{productId}":
      return json({ name: "Matrix probe", price: 1.0, inventoryStatus: "IN_STOCK" });
    case "POST /api/orders/checkout":
      return json({ paymentMethodId: "pm_matrix", shippingPostalCode: "00000" });
    case "POST /internal/payments/authorize":
      return json({ orderId: "matrix-probe", userSub: ALICE_SUB, amount: 1.0, currency: "USD", paymentMethodId: "pm_matrix" });
    case "POST /internal/resolve":
      return json({ sid: "matrix-probe" });
    case "POST /backchannel-logout":
      return { contentType: "application/x-www-form-urlencoded", body: "logout_token=not-a-jwt" };
    default:
      return null;
  }
}

function b64url(value: unknown): string {
  return Buffer.from(JSON.stringify(value)).toString("base64url");
}

// An unsigned (alg=none) token whose claims would pass every other check for the target, so
// the only thing that can reject it is the signature requirement.
function algNoneToken(path: string): string {
  const now = Math.floor(Date.now() / 1000);
  const base = { iss: ISSUER, sub: ALICE_SUB, iat: now, exp: now + 600, typ: "Bearer" };
  const claims = path.startsWith("/internal/carts")
    ? { ...base, aud: "cart-service", azp: "order-service", scope: "carts:read carts:write" }
    : path.startsWith("/internal/payments")
      ? { ...base, aud: "payment-service", azp: "order-service", scope: "payments:authorize" }
      : {
          ...base,
          aud: "commerce-api",
          azp: "commerce-auth",
          scope: "openid cart:read cart:write orders:read orders:write",
          realm_access: { roles: ["catalog:write", "admin"] }
        };
  return `${b64url({ alg: "none", typ: "JWT" })}.${b64url(claims)}.`;
}

// Runs inside the order-service container: the services have no host ports, and the
// order-service client secret stays in that container's environment.
const IN_NETWORK_SCRIPT = `
tok=""
mint() { curl -s -X POST "$TOKEN_URL" -d grant_type=client_credentials -d client_id="$1" \\
  -d client_secret="$2" --data-urlencode "scope=$3" \\
  | sed -n 's/.*"access_token":"\\([^"]*\\)".*/\\1/p'; }
case "$CALLER" in
  s2s-cart) tok=$(mint order-service "$ORDER_CART_CLIENT_SECRET" "cart.audience carts:read carts:write") ;;
  s2s-payment) tok=$(mint order-service "$ORDER_PAYMENT_CLIENT_SECRET" "payment.audience payments:authorize") ;;
  s2s-probe) tok=$(mint payment-probe "$PROBE_SECRET" "payment.audience payments:authorize") ;;
  direct-garbage) tok="not.a.jwt" ;;
  direct-alg-none) tok="$FORGED" ;;
esac
case "$CALLER" in s2s-*) [ -n "$tok" ] || { echo MINT_FAILED; exit 0; } ;; esac
set --
[ -n "$tok" ] && set -- -H "Authorization: Bearer $tok"
[ "$CALLER" = direct-spoofed ] && set -- -H "X-User-Sub: $ALICE" -H "X-User-Id: $ALICE" \\
  -H "X-Forwarded-User: alice" -H "X-Auth-Request-User: alice" -H "X-Roles: catalog:write" \\
  -H "X-Forwarded-Groups: /merchants" -H "Remote-User: alice"
[ -n "$BODY" ] && set -- "$@" -H "Content-Type: $CT" --data-binary "$BODY"
curl -s -w '\\n%{http_code}' -X "$METHOD" -H "Idempotency-Key: matrix-probe" "$@" "http://$TARGET$URLPATH"
`;

function runInNetwork(row: Row, method: string, template: string): Outcome {
  const payload = bodyFor(method, template);
  const env = {
    CALLER: row.caller,
    METHOD: method,
    TARGET: row.via.slice("svc:".length),
    URLPATH: row.path,
    TOKEN_URL,
    PROBE_SECRET,
    ALICE: ALICE_SUB,
    FORGED: row.caller === "direct-alg-none" ? algNoneToken(row.path) : "",
    BODY: payload?.body ?? "",
    CT: payload?.contentType ?? ""
  };
  const args = ["compose", "exec", "-T"];
  for (const [k, v] of Object.entries(env)) args.push("-e", `${k}=${v}`);
  args.push("order-service", "sh", "-c", IN_NETWORK_SCRIPT);
  const out = execFileSync("docker", args, { cwd: ROOT, encoding: "utf8", timeout: 30_000 }).trimEnd();
  if (out === "MINT_FAILED") return { status: "MINT_FAILED", body: "" };
  const cut = out.lastIndexOf("\n");
  return { status: out.slice(cut + 1), body: out.slice(0, Math.max(cut, 0)) };
}

const GW_CALLERS = {
  anon: { user: null },
  "forged-sid": { user: null, headers: { Cookie: `sid=matrix-forged-${RUN}` } },
  "anon-bearer": { user: null, headers: { Authorization: "Bearer not.a.jwt" } },
  alice: { user: "alice" },
  "alice-bearer": { user: "alice", headers: { Authorization: "Bearer not.a.jwt" } },
  "alice-no-csrf": { user: "alice", csrf: "omit" },
  "alice-bad-csrf": { user: "alice", csrf: "wrong" },
  admin: { user: "admin" },
  "admin-bearer": { user: "admin", headers: { Authorization: "Bearer not.a.jwt" } },
  merchant: { user: "merchant" },
  "merchant-no-csrf": { user: "merchant", csrf: "omit" }
} as const satisfies Record<string, { user: string | null; headers?: Record<string, string>; csrf?: "omit" | "wrong" }>;

type GwCaller = keyof typeof GW_CALLERS;

async function runThroughGateway(
  row: Row,
  method: string,
  template: string,
  sessions: Map<string, BrowserContext>,
  anonymous: APIRequestContext
): Promise<Outcome> {
  const caller = GW_CALLERS[row.caller as GwCaller] as {
    user: string | null;
    headers?: Record<string, string>;
    csrf?: "omit" | "wrong";
  };
  if (!caller) throw new Error(`unknown gateway caller '${row.caller}'`);
  const context = caller.user ? sessions.get(caller.user) : undefined;
  const api = context ? context.request : anonymous;
  const headers: Record<string, string> = { Accept: "application/json", ...(caller.headers ?? {}) };
  if (context && !["GET", "HEAD"].includes(method) && caller.csrf !== "omit") {
    const xsrf = (await context.cookies(APP_ORIGIN)).find((c) => c.name === "XSRF-TOKEN")?.value ?? "";
    headers["X-XSRF-TOKEN"] = caller.csrf === "wrong" ? `${xsrf}x` : xsrf;
  }
  const payload = bodyFor(method, template);
  if (payload) headers["Content-Type"] = payload.contentType;
  if (template === "/api/orders/checkout") headers["Idempotency-Key"] = `matrix-${RUN}`;
  const res = await api.fetch(`${APP_ORIGIN}${row.path}`, {
    method,
    headers,
    data: payload?.body,
    maxRedirects: 0,
    failOnStatusCode: false
  });
  return { status: String(res.status()), body: await res.text() };
}

function pointerExists(pointer: string): boolean {
  const [kind, ref] = [pointer.slice(0, pointer.indexOf(":")), pointer.slice(pointer.indexOf(":") + 1)];
  if (kind === "e2e") return existsSync(resolve(ROOT, ref));
  if (kind !== "unit") return false;
  const [cls, method] = ref.split("#");
  const found = execFileSync("find", [".", "-path", "*/src/test/*", "-name", `${cls}.java`, "-not", "-path", "*/node_modules/*"], {
    cwd: ROOT,
    encoding: "utf8"
  }).split("\n")[0] ?? "";
  if (!found) return false;
  return method ? readFileSync(resolve(ROOT, found), "utf8").includes(`void ${method}(`) : true;
}

function matches(expected: string, actual: string): boolean {
  return expected === "2xx" ? /^2\d\d$/.test(actual) : expected === actual;
}

test("SEC-ACCESS-MATRIX: every surface x caller cell matches the documented policy", async ({ browser }) => {
  test.skip(process.env.E2E_FULL_STACK !== "1", "requires live local stack");
  test.setTimeout(10 * 60_000);

  const rows = readMatrix();
  const sessions = new Map<string, BrowserContext>();
  for (const user of ["alice", "admin", "merchant"]) {
    const context = await browser.newContext({ baseURL: APP_ORIGIN });
    await loginAs(await context.newPage(), user);
    sessions.set(user, context);
  }
  const anonymous = await request.newContext();

  const lines: string[] = [];
  const failures: string[] = [];
  let passed = 0;
  let elsewhere = 0;
  try {
    for (const row of rows) {
      const label = `${row.surface} via ${row.via} as ${row.caller}`;
      if (/^(unit|e2e):/.test(row.expect)) {
        if (pointerExists(row.expect)) {
          elsewhere++;
          lines.push(`COVERED  ${label} -> ${row.expect}`);
        } else {
          failures.push(`${label}: pointer ${row.expect} does not exist`);
        }
        continue;
      }
      const [method = "", template = ""] = row.surface.split(" ");
      const outcome = row.via === "gw"
        ? await runThroughGateway(row, method, template, sessions, anonymous)
        : runInNetwork(row, method, template);
      const leaked = TOKEN_MATERIAL_RE.test(outcome.body);
      if (matches(row.expect, outcome.status) && !leaked) {
        passed++;
        lines.push(`PASS     ${label} -> ${outcome.status}`);
      } else {
        const detail = leaked ? "token material in response body" : `expected ${row.expect}, got ${outcome.status}`;
        lines.push(`FAIL     ${label} -> ${detail} (${row.why})`);
        failures.push(`${label}: ${detail}`);
      }
    }
  } finally {
    for (const context of sessions.values()) await context.close();
    await anonymous.dispose();
    execFileSync("docker", ["compose", "exec", "-T", "postgres", "psql", "-U", process.env.POSTGRES_USER ?? "commerce",
      "-d", "catalog_db", "-c", "DELETE FROM products WHERE sku LIKE 'SKU-MATRIX-%'"], { cwd: ROOT, stdio: "ignore" });
  }

  console.log(lines.join("\n"));
  console.log(`SEC-ACCESS-MATRIX cells=${rows.length} live-pass=${passed} covered-elsewhere=${elsewhere} fail=${failures.length}`);
  expect(failures, failures.join("\n")).toEqual([]);
});
