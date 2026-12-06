import { afterEach, describe, expect, it, vi } from "vitest";

import {
  displayAddressUsdt,
  formatChangePercent,
  formatUsdtValue,
} from "./displayAddressUsdt";

describe("formatUsdtValue", () => {
  it("formats USDT with grouping", () => {
    expect(formatUsdtValue(98432.1)).toBe("98,432.10 USDT");
  });
});

describe("formatChangePercent", () => {
  it("shows the sign and two decimals", () => {
    expect(formatChangePercent(2.3161)).toBe("+2.32%");
    expect(formatChangePercent(-1.5)).toBe("-1.50%");
    expect(formatChangePercent(0)).toBe("+0.00%");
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
          change_percent: 2.3161,
        }),
      })),
    );

    const value = await displayAddressUsdt("http://localhost:3000", "bc1qtest", 1710000000);
    expect(value).toEqual({ value: "98,432.10 USDT", change: "+2.32%" });
    expect(fetch).toHaveBeenCalledWith(
      "http://localhost:3000/bitcoin/address/bc1qtest?timestamp=1710000000",
    );
  });

  it("leaves the change out when the API has no day before", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: true,
        json: async () => ({ address: "bc1qtest", address_amount: 150000, usdt: 98432.1 }),
      })),
    );

    expect(await displayAddressUsdt("http://localhost:3000", "bc1qtest")).toEqual({
      value: "98,432.10 USDT",
      change: undefined,
    });
    expect(fetch).toHaveBeenCalledWith("http://localhost:3000/bitcoin/address/bc1qtest");
  });
});
