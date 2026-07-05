import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("@/auth", () => ({
  callApi: vi.fn()
}));

import { callApi } from "@/auth";
import { fetchOrders, isCatalogProduct } from "@/lib/commerce";

describe("commerce order fetchers", () => {
  beforeEach(() => {
    vi.mocked(callApi).mockReset();
  });

  it("accepts a valid empty order list response with no nextCursor", async () => {
    vi.mocked(callApi).mockResolvedValue(Response.json({ items: [] }));
    const page = await fetchOrders(new AbortController().signal);
    expect(page).toEqual({ items: [] });
  });

  it("rejects a null nextCursor — backend must omit the field, not send null", async () => {
    vi.mocked(callApi).mockResolvedValue(Response.json({ items: [], nextCursor: null }));
    await expect(fetchOrders(new AbortController().signal)).rejects.toThrow(
      "Orders response had an unexpected shape"
    );
  });

  it("surfaces RFC 9457 detail instead of an opaque status string", async () => {
    vi.mocked(callApi).mockResolvedValue(Response.json(
      { type: "https://errors.example.com/order/idempotency-conflict", detail: "key reused" },
      { status: 409, headers: { "Content-Type": "application/problem+json" } }
    ));

    await expect(fetchOrders(new AbortController().signal)).rejects.toThrow("key reused");
  });
});

describe("catalog product validation", () => {
  const product = {
    id: "6801HWW000000",
    sku: "SKU-1",
    name: "Starter Mug",
    priceCents: 1250,
    currency: "USD",
    inventoryStatus: "IN_STOCK"
  };

  it("rejects protocol-relative image URLs", () => {
    expect(isCatalogProduct({ ...product, imageUrl: "//evil.example/tracker.gif" })).toBe(false);
    expect(isCatalogProduct({ ...product, imageUrl: "/\\evil.example/tracker.gif" })).toBe(false);
  });

  it("accepts same-origin image paths", () => {
    expect(isCatalogProduct({ ...product, imageUrl: "/images/starter-mug.png" })).toBe(true);
    expect(isCatalogProduct({ ...product, imageUrl: "./images/starter-mug.png" })).toBe(true);
  });
});
