import { afterEach, describe, expect, it, vi } from "vitest";

import {
  displayAddressUsdt,
  displayPortfolioTotal,
  formatUsdtValue,
} from "./displayAddressUsdt";

describe("formatUsdtValue", () => {
  it("formats USDT with grouping", () => {
    expect(formatUsdtValue(98432.1)).toBe("98,432.10 USDT");
  });
});

describe("displayAddressUsdt", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("fetches address value and formats USDT", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          address: "bc1qtest",
          address_amount: 150000,
          usdt: 98432.1,
        }),
      })),
    );

    const value = await displayAddressUsdt("http://localhost:3000", "bc1qtest", 1710000000);
    expect(value).toBe("98,432.10 USDT");
    expect(fetch).toHaveBeenCalledWith(
      "http://localhost:3000/bitcoin/address/bc1qtest?timestamp=1710000000",
    );
  });
});

describe("displayPortfolioTotal", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("fetches the total of the registered addresses with the access token", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          address_count: 2,
          address_amount: 200000,
          usdt: 131242.8,
        }),
      })),
    );

    const total = await displayPortfolioTotal("http://localhost:3000", "token-1", 1710000000);
    expect(total).toBe("131,242.80 USDT");
    expect(fetch).toHaveBeenCalledWith(
      "http://localhost:3000/bitcoin/addresses/total?timestamp=1710000000",
      { headers: { Authorization: "Bearer token-1" } },
    );
  });

  it("asks for the default day when no timestamp is given", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: true,
        json: async () => ({ address_count: 0, address_amount: 0, usdt: 0 }),
      })),
    );

    expect(await displayPortfolioTotal("http://localhost:3000", "token-1")).toBe("0.00 USDT");
    expect(fetch).toHaveBeenCalledWith("http://localhost:3000/bitcoin/addresses/total", {
      headers: { Authorization: "Bearer token-1" },
    });
  });

  it("rejects a refused request", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({ ok: false, status: 401, json: async () => ({}) })),
    );

    await expect(displayPortfolioTotal("http://localhost:3000", "expired")).rejects.toThrow(
      "api 401",
    );
  });

  it("rejects a response without the value", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({ ok: true, json: async () => ({ address_count: 1 }) })),
    );

    await expect(displayPortfolioTotal("http://localhost:3000", "token-1")).rejects.toThrow(
      "missing usdt field",
    );
  });
});
