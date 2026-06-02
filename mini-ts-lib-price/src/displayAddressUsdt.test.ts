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
