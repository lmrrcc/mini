import { afterEach, describe, expect, it, vi } from "vitest";

import {
  displayAddressUsdt,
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
          fee_usdt: 492.1605,
          net_usdt: 97939.9395,
        }),
      })),
    );

    const value = await displayAddressUsdt("http://localhost:3000", "bc1qtest", 1710000000);
    expect(value).toEqual({
      value: "98,432.10 USDT",
      fee: "492.16 USDT",
      net: "97,939.94 USDT",
    });
    expect(fetch).toHaveBeenCalledWith(
      "http://localhost:3000/bitcoin/address/bc1qtest?timestamp=1710000000",
    );
  });

  it("rejects a response without the fee", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          address: "bc1qtest",
          address_amount: 150000,
          usdt: 98432.1,
          net_usdt: 97939.9395,
        }),
      })),
    );

    await expect(displayAddressUsdt("http://localhost:3000", "bc1qtest")).rejects.toThrow(
      "missing fee_usdt field",
    );
    expect(fetch).toHaveBeenCalledWith("http://localhost:3000/bitcoin/address/bc1qtest");
  });
});
