import { describe, expect, it } from "vitest";
import { ApiError } from "@/lib/commerce";
import { queryClient } from "@/lib/query-client";

describe("queryClient retry policy", () => {
  const retry = queryClient.getDefaultOptions().queries?.retry;

  it("does not retry deterministic API 4xx responses", () => {
    expect(typeof retry).toBe("function");
    expect((retry as (failureCount: number, error: Error) => boolean)(
      0,
      new ApiError("unauthorized", 401)
    )).toBe(false);
  });

  it("allows one retry for transient failures", () => {
    expect((retry as (failureCount: number, error: Error) => boolean)(
      0,
      new ApiError("gateway timeout", 503)
    )).toBe(true);
    expect((retry as (failureCount: number, error: Error) => boolean)(
      1,
      new ApiError("gateway timeout", 503)
    )).toBe(false);
  });
});
