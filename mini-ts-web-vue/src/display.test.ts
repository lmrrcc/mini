import { mount } from "@vue/test-utils";
import { afterEach, describe, expect, it, vi } from "vitest";

import App from "./App.vue";

describe("App", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("renders formatted USDT from API response", async () => {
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

    const wrapper = mount(App, {
      props: {
        apiBase: "http://localhost:3000",
        address: "bc1qtest",
        timestamp: 1710000000,
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.get("[data-testid=usdt-value]").text()).toBe("98,432.10 USDT");
    });
    expect(wrapper.find("[data-testid=portfolio-total]").exists()).toBe(false);
  });

  it("shows the total of the registered addresses when it has an access token", async () => {
    const fetchMock = vi.fn(async (url: string) => ({
      ok: true,
      json: async () =>
        url.includes("/bitcoin/addresses/total")
          ? { address_count: 2, address_amount: 200000, usdt: 131242.8 }
          : { address: "bc1qtest", address_amount: 150000, usdt: 98432.1 },
    }));
    vi.stubGlobal("fetch", fetchMock);

    const wrapper = mount(App, {
      props: {
        apiBase: "http://localhost:3000",
        address: "bc1qtest",
        timestamp: 1710000000,
        accessToken: "token-1",
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.get("[data-testid=portfolio-total]").text()).toBe("Total 131,242.80 USDT");
    });
    expect(fetchMock).toHaveBeenCalledWith(
      "http://localhost:3000/bitcoin/addresses/total?timestamp=1710000000",
      { headers: { Authorization: "Bearer token-1" } },
    );
  });

  it("shows an error when the total is refused", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) =>
        url.includes("/bitcoin/addresses/total")
          ? { ok: false, status: 401, json: async () => ({}) }
          : {
              ok: true,
              json: async () => ({ address: "bc1qtest", address_amount: 150000, usdt: 98432.1 }),
            },
      ),
    );

    const wrapper = mount(App, {
      props: { apiBase: "http://localhost:3000", address: "bc1qtest", accessToken: "expired" },
    });

    await vi.waitFor(() => {
      expect(wrapper.get("[data-testid=portfolio-total]").text()).toBe("Total error");
    });
    await vi.waitFor(() => {
      expect(wrapper.get("[data-testid=usdt-value]").text()).toBe("98,432.10 USDT");
    });
  });

  it("shows error when fetch fails", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        throw new Error("network down");
      }),
    );

    const wrapper = mount(App, {
      props: {
        apiBase: "http://localhost:3000",
        address: "bc1qtest",
        timestamp: 1710000000,
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.get("[data-testid=error-message]").text()).toContain("network down");
    });
  });

  it("shows error when response is not ok", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: false,
        status: 503,
        json: async () => ({}),
      })),
    );

    const wrapper = mount(App, {
      props: {
        apiBase: "http://localhost:3000",
        address: "bc1qtest",
        timestamp: 1710000000,
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.get("[data-testid=error-message]").text()).toContain("503");
    });
  });

  it("shows error when usdt field is missing", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          address: "bc1qtest",
          address_amount: 150000,
        }),
      })),
    );

    const wrapper = mount(App, {
      props: {
        apiBase: "http://localhost:3000",
        address: "bc1qtest",
        timestamp: 1710000000,
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.get("[data-testid=error-message]").text()).toContain("usdt");
    });
  });
});
