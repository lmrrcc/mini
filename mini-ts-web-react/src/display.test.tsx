import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import { App } from "./App";

describe("App", () => {
  afterEach(() => {
    cleanup();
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

    render(
      <App apiBase="http://localhost:3000" address="bc1qtest" timestamp={1710000000} />,
    );

    await waitFor(() => {
      expect(screen.getByTestId("usdt-value")).toHaveTextContent("98,432.10 USDT");
    });
    expect(screen.queryByTestId("portfolio-total")).toBeNull();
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

    render(
      <App
        apiBase="http://localhost:3000"
        address="bc1qtest"
        timestamp={1710000000}
        accessToken="token-1"
      />,
    );

    await waitFor(() => {
      expect(screen.getByTestId("portfolio-total")).toHaveTextContent("Total 131,242.80 USDT");
    });
    expect(screen.getByTestId("usdt-value")).toHaveTextContent("98,432.10 USDT");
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

    render(<App apiBase="http://localhost:3000" address="bc1qtest" accessToken="expired" />);

    await waitFor(() => {
      expect(screen.getByTestId("portfolio-total")).toHaveTextContent("Total error");
    });
    await waitFor(() => {
      expect(screen.getByTestId("usdt-value")).toHaveTextContent("98,432.10 USDT");
    });
  });
});
