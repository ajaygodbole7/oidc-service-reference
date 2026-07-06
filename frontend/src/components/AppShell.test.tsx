import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider, createMemoryHistory } from "@tanstack/react-router";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { createAppRouter } from "../router";

// Sign-out is mocked to a resolved no-op (the real one does a full-page navigation); the point of
// this test is the AppShell logout Action's OTHER responsibility — clearing the query cache so a
// second user on the same browser can never read the first user's cached cart/orders. loginHref
// and callApi are preserved so the router and data fetching keep working.
vi.mock("@/auth", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/auth")>();
  return { ...actual, signOut: vi.fn().mockResolvedValue(undefined) };
});

function setupFetch(routes: Record<string, () => Response | Promise<Response>>) {
  return vi.spyOn(global, "fetch").mockImplementation(async (input) => {
    const url =
      typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
    const handler = routes[url];
    if (!handler) throw new Error(`unhandled fetch: ${url}`);
    return handler();
  });
}

describe("AppShell logout", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("clears the query cache on sign-out so no prior-user data survives", async () => {
    setupFetch({
      "/auth/me": () =>
        Response.json({ sub: "alice-123", preferred_username: "alice", roles: ["user"] }),
      "/api/cart": () =>
        Response.json({ id: "alice-cart", items: [], currency: "USD" })
    });

    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const router = createAppRouter(queryClient);
    Object.assign(router.options, { history: createMemoryHistory({ initialEntries: ["/"] }) });
    render(
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    );

    // Authenticated: the sign-out control renders once /auth/me resolves.
    const signOutButton = await screen.findByRole("button", { name: /sign out/i });
    const signOutForm = signOutButton.closest("form");
    expect(signOutForm).not.toBeNull();

    // Assert the Action evicts the whole cache. (Asserting an empty cache afterward would be
    // flaky: this still-mounted shell's own useMe/useCart queries refetch and repopulate the
    // moment clear() runs — in the real app the full-page logout navigation unmounts them.)
    const clearSpy = vi.spyOn(queryClient, "clear");

    // React 19 form Action runs on the submit event (jsdom does not implement requestSubmit).
    fireEvent.submit(signOutForm!);

    await waitFor(() => expect(clearSpy).toHaveBeenCalled());
  });
});
