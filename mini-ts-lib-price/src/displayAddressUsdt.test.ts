import { afterEach, describe, expect, it, vi } from "vitest";

import {
  AddressValueError,
  displayAddressUsdt,
  fetchAddressValue,
  formatUsdtValue,
} from "./displayAddressUsdt";

function stubFetchOnce(response: {
  ok: boolean;
  status?: number;
  json?: () => Promise<unknown>;
}): void {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => ({
      ok: response.ok,
      status: response.status ?? (response.ok ? 200 : 500),
      json: response.json ?? (async () => ({})),
    })),
  );
}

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
    stubFetchOnce({
      ok: true,
      json: async () => ({ address: "bc1qtest", address_amount: 150000, usdt: 98432.1 }),
    });
    const value = await displayAddressUsdt("http://localhost:3000", "bc1qtest", 1710000000);
    expect(value).toBe("98,432.10 USDT");
    expect(fetch).toHaveBeenCalledWith(
      "http://localhost:3000/bitcoin/address/bc1qtest?timestamp=1710000000",
    );
  });

  it("throws AddressValueError on a non-ok response", async () => {
    stubFetchOnce({ ok: false, status: 404 });
    await expect(
      fetchAddressValue("http://localhost:3000", "bc1qtest", 1710000000),
    ).rejects.toBeInstanceOf(AddressValueError);
  });

  it("rejects a response whose usdt field is not a finite number", async () => {
    stubFetchOnce({
      ok: true,
      json: async () => ({ address: "bc1qtest", address_amount: 150000, usdt: "oops" }),
    });
    await expect(
      fetchAddressValue("http://localhost:3000", "bc1qtest", 1710000000),
    ).rejects.toBeInstanceOf(AddressValueError);
  });
});
