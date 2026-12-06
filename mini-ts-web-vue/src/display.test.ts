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
          fee_usdt: 492.1605,
          net_usdt: 97939.9395,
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
      expect(wrapper.get("[data-testid=usdt-fee]").text()).toBe("Fee 492.16 USDT");
      expect(wrapper.get("[data-testid=usdt-net]").text()).toBe("Net 97,939.94 USDT");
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
